package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.ComponentName
import android.graphics.Rect
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.EditText
import androidx.emoji2.text.EmojiCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.kazumaproject.tenkey.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Lives in the test APK process so its resume cannot trigger the IME's EmojiCompatInitializer. */
class EmojiTestEditor : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val editor = EditText(this).apply { setSingleLine() }
        setContentView(editor)
        editor.requestFocus()
    }
}

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class ImeEmojiStartupDeviceTest {
    private val device = InstrumentationRegistry.getInstrumentation()
    private val automation get() = device.uiAutomation
    private val editorPackage get() = device.context.packageName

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

    private fun openExternalEditor() {
        shell("am start -W -n $editorPackage/${EmojiTestEditor::class.java.name}")
        await("External test editor did not open") { externalEditor() != null }
    }

    private fun externalEditor(): AccessibilityNodeInfo? =
        automation.windows.asSequence().mapNotNull { it.root }
            .firstOrNull { it.packageName == editorPackage }?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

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
        val before = requireNotNull(externalEditor()).text?.toString().orEmpty()
        shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
        await("Software key did not change the external editor") {
            val after = externalEditor()?.text?.toString()
            !after.isNullOrEmpty() && after != before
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
        val originalFlags = automation.serviceInfo.flags
        val emoji = EmojiCompat.reset(config)
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            shell("input keyevent KEYCODE_HOME")
            shell("ime enable ${target.flattenToString()}")
            shell("ime set ${target.flattenToString()}")
            assertEquals(EmojiCompat.LOAD_STATE_DEFAULT, emoji.loadState)
            openExternalEditor()
            await("IME-first display did not start the metadata loader") { pending.get() != null }
            assertTrue("Expected an empty initial editor", externalEditor()?.text.isNullOrEmpty())
            tapKeyAndAwaitEdit(R.id.key_1)
            assertEquals(EmojiCompat.LOAD_STATE_LOADING, emoji.loadState)

            pending.get().onFailed(IllegalStateException("Synthetic unavailable font"))
            shell("input keyevent KEYCODE_HOME")
            await("Editor did not close") { externalEditor() == null }
            openExternalEditor()
            tapKeyAndAwaitEdit(R.id.key_2)
            assertEquals(EmojiCompat.LOAD_STATE_FAILED, emoji.loadState)
            assertEquals(1, attempts.get())
        } finally {
            shell("input keyevent KEYCODE_HOME")
            if (ComponentName.unflattenFromString(previous) != null) shell("ime set $previous")
            if (!enabled) shell("ime disable ${target.flattenToString()}")
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
            EmojiCompat.reset(original)
        }
    }
}
