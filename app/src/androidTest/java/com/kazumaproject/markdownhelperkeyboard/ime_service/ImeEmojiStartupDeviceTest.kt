package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.inspector.WindowInspector
import androidx.core.content.ContextCompat
import androidx.emoji2.text.EmojiCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.tenkey.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class ImeEmojiStartupDeviceTest {
    private val device = InstrumentationRegistry.getInstrumentation()
    private val automation get() = device.uiAutomation
    private val editorPackage get() = device.context.packageName
    private val edits = AtomicInteger(-1)
    private val imeVisible = AtomicBoolean()
    private val editorState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            edits.set(intent.getIntExtra("edits", -1))
            imeVisible.set(intent.getBooleanExtra("visible", false))
        }
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
            .bufferedReader().use { it.readText().trim() }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        throw AssertionError(description)
    }

    private fun requestIme(visible: Boolean) {
        val component = "$editorPackage/${EmojiTestEditor::class.java.name}"
        shell("am start -W --activity-single-top -n $component --es observer ${device.targetContext.packageName} --ez show $visible")
        await("External editor did not report requested IME visibility ($visible)") { imeVisible.get() == visible }
    }

    private fun tapKeyAndAwaitEdit(keyId: Int) {
        val bounds = Rect()
        await("Software key did not appear") {
            device.runOnMainSync {
                bounds.setEmpty()
                val key = WindowInspector.getGlobalWindowViews()
                    .mapNotNull { it.findViewById<View>(keyId) }
                    .firstOrNull { it.isShown && it.width > 0 && it.height > 0 }
                if (key != null) {
                    val xy = IntArray(2).also(key::getLocationOnScreen)
                    bounds.set(xy[0], xy[1], xy[0] + key.width, xy[1] + key.height)
                }
            }
            !bounds.isEmpty
        }
        val before = edits.get()
        shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
        await("Software key did not change the external editor") {
            edits.get() > before
        }
    }

    @Test fun imeAloneStartsLoadingAndAcceptsInputWhileMetadataIsUnavailable() {
        val target = ComponentName(device.targetContext, IMEService::class.java)
        val previous = shell("settings get secure default_input_method")
        val enabled = shell("ime list -s").lineSequence().any { ComponentName.unflattenFromString(it) == target }
        val original = EmojiCompat.get() // The normal Startup provider must already have configured it.
        val attempts = AtomicInteger()
        val pending = AtomicReference<EmojiCompat.MetadataRepoLoaderCallback>()
        val config = object : EmojiCompat.Config(EmojiCompat.MetadataRepoLoader { callback ->
            attempts.incrementAndGet()
            pending.set(callback)
        }) {}
        config.setMetadataLoadStrategy(EmojiCompat.LOAD_STRATEGY_MANUAL)
        val emoji = EmojiCompat.reset(config)
        try {
            ContextCompat.registerReceiver(device.targetContext, editorState, IntentFilter(EmojiTestEditor.STATE),
                ContextCompat.RECEIVER_EXPORTED)
            shell("input keyevent KEYCODE_HOME")
            shell("ime enable ${target.flattenToString()}")
            shell("ime set ${target.flattenToString()}")
            assertEquals(EmojiCompat.LOAD_STATE_DEFAULT, emoji.loadState)
            requestIme(visible = true)
            await("IME-first display did not start the metadata loader") { pending.get() != null }
            assertEquals("Expected a fresh test editor", 0, edits.get())
            tapKeyAndAwaitEdit(R.id.key_1)
            assertEquals(EmojiCompat.LOAD_STATE_LOADING, emoji.loadState)

            pending.get().onFailed(IllegalStateException("Synthetic unavailable font"))
            requestIme(visible = false)
            requestIme(visible = true)
            tapKeyAndAwaitEdit(R.id.key_2)
            assertEquals(EmojiCompat.LOAD_STATE_FAILED, emoji.loadState)
            assertEquals(1, attempts.get())
        } finally {
            shell("input keyevent KEYCODE_HOME")
            if (ComponentName.unflattenFromString(previous) != null) shell("ime set $previous")
            if (!enabled) shell("ime disable ${target.flattenToString()}")
            device.targetContext.unregisterReceiver(editorState)
            EmojiCompat.reset(original)
        }
    }
}
