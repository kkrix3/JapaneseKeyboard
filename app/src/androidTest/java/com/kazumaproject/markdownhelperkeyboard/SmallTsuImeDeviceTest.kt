package com.kazumaproject.markdownhelperkeyboard

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ContextWrapper
import android.graphics.Paint
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.view.MotionEvent
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.kazumaproject.custom_keyboard.data.KeyData
import com.kazumaproject.custom_keyboard.haptics.CustomHapticPreferences
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.custom_keyboard.view.AutoSizeButton
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.tenkey.TenKey
import com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService
import com.kazumaproject.markdownhelperkeyboard.ime_service.di.AppModule
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.ui.KeyboardEditorViewModel
import com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Uses the real IME and editor in an isolated disposable Feature testbench.
 * Run :app:connectedFullStandardDebugAndroidTest with -PpreviewDeviceTest=true (or the existing -PfeatureDeviceTest=true)
 * and -Pandroid.testInstrumentationRunnerArguments.class=com.kazumaproject.markdownhelperkeyboard.SmallTsuImeDeviceTest.
 */
@RunWith(AndroidJUnit4::class)
// Run the general IME/input checks before timing-sensitive effect checks on a booting
// emulator. Each case still creates its own editor and sets its own preferences.
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SmallTsuImeDeviceTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val automation get() = ins.uiAutomation
    private val keyWindowIds = mutableMapOf<Rect, Int>()
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        automation.executeShellCommand(command)).bufferedReader().use { it.readText() }
    private fun key(label: String): Rect {
        val deadline = SystemClock.uptimeMillis() + 15000
        while (SystemClock.uptimeMillis() < deadline) {
            // Like upstream's FloatingCursorDeviceTest, query the label directly:
            // recursively reading both docked/floating trees can take seconds per
            // key and exhaust the geometry deadline. Prefer the topmost window.
            if (android.os.Build.VERSION.SDK_INT >= 33) automation.clearCache()
            automation.windows.sortedByDescending { it.layer }.asSequence()
                .mapNotNull { it.root }
                .flatMap { it.findAccessibilityNodeInfosByText(label).asSequence() }
                .firstOrNull { it.packageName?.toString() == ins.targetContext.packageName &&
                it.isVisibleToUser && it.isClickable &&
                it.text?.toString()?.lineSequence()?.firstOrNull()?.trim() == label
            }?.let { node ->
                return Rect().also { bounds ->
                    node.getBoundsInScreen(bounds)
                    keyWindowIds[Rect(bounds)] = node.windowId
                }
            }
            SystemClock.sleep(100)
        }
        error("Missing key $label; windows=" + automation.windows.joinToString { "${it.id}/${it.type}/${it.layer}" })
    }
    private fun awaitStableKeyboard() {
        var previous: Rect? = null
        var unchanged = 0
        val samples = mutableListOf<Rect>()
        val deadline = SystemClock.uptimeMillis() + 15000
        while (SystemClock.uptimeMillis() < deadline) {
            val bounds = key("あ")
            samples.add(Rect(bounds))
            unchanged = if (bounds == previous) unchanged + 1 else 0
            if (unchanged >= 3) return
            previous = bounds
            SystemClock.sleep(100)
        }
        error("Keyboard geometry did not settle: $samples")
    }
    private data class StrokeTime(val down: Long, val up: Long)

    private fun keyboardRootAt(rect: Rect): View {
        fun containsKeyboard(view: View): Boolean {
            if (!view.isShown) return false
            if (view is FlickKeyboardView || view is TenKey) return true
            return view is ViewGroup && (0 until view.childCount).any { containsKeyboard(view.getChildAt(it)) }
        }
        // Floating mode can leave both the docked IME and popup roots attached.
        // Match the accessibility window that supplied the actual visible key,
        // rather than choosing an arbitrary overlapping keyboard root.
        val expectedWindow = checkNotNull(keyWindowIds[rect])
        val windows = WindowInspector.getGlobalWindowViews().map { root ->
            val node = root.createAccessibilityNodeInfo()
            val id = node?.windowId ?: -1
            node?.recycle()
            root to id
        }
        val roots = windows.filter { (root, id) ->
            id == expectedWindow && root.windowVisibility == View.VISIBLE && containsKeyboard(root)
        }.map { it.first }
        check(roots.size == 1) {
            "Expected visible IME accessibility window $expectedWindow at $rect; roots=" +
                windows.joinToString { (view, id) -> "$id/${view.windowVisibility}/${view.javaClass.simpleName}" }
        }
        return roots.single()
    }

    private fun tap(rect: Rect) {
        // Keep the OS path for independent immediate-input and editor-caret cases.
        val start = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val motion = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                rect.exactCenterX(), rect.exactCenterY(), 0)
            motion.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(automation.injectInputEvent(motion, true)) } finally { motion.recycle() }
            if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(25)
        }
        SystemClock.sleep(35)
    }

    private fun tapPair(rect: Rect, flickSecond: Boolean = false, gapMillis: Long = 80) {
        var root: View? = null
        // Select the actual key's window before starting the gesture clock.
        ins.runOnMainSync { root = keyboardRootAt(rect) }
        val target = checkNotNull(root)
        val handler = Handler(Looper.getMainLooper())
        val finished = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        fun enqueueStroke(flick: Boolean, last: Boolean): StrokeTime {
            val start = SystemClock.uptimeMillis()
            var up = start
            val actions = if (flick) listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)
                else listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)
            for (action in actions) {
                val time = SystemClock.uptimeMillis()
                if (action == MotionEvent.ACTION_UP) up = time
                val motion = MotionEvent.obtain(start, time, action,
                    rect.exactCenterX() - (if (flick && action != MotionEvent.ACTION_DOWN) rect.width().toFloat() else 0f),
                    rect.exactCenterY(), 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
                // Queue timestamped events as the OS does. Waiting for each main-thread
                // dispatch would turn test-runner overhead into an artificial long hold.
                check(handler.post {
                    try {
                        val position = IntArray(2); target.getLocationOnScreen(position)
                        motion.offsetLocation(-position[0].toFloat(), -position[1].toFloat())
                        check(target.dispatchTouchEvent(motion))
                    } catch (error: Throwable) { failure.compareAndSet(null, error) }
                    finally {
                        motion.recycle()
                        if (last && action == MotionEvent.ACTION_UP) finished.countDown()
                    }
                })
                if (action != MotionEvent.ACTION_UP) SystemClock.sleep(25)
            }
            return StrokeTime(start, up)
        }
        val first = enqueueStroke(flick = false, last = false)
        SystemClock.sleep(gapMillis)
        val second = enqueueStroke(flick = flickSecond, last = true)
        val interval = second.down - first.up
        android.util.Log.i("SmallTsuTest", "injected pair gap=${interval}ms firstHold=${first.up-first.down}ms")
        check(finished.await(5, TimeUnit.SECONDS)) { "Real IME did not process the queued gesture" }
        failure.get()?.let { throw it }
        assertTrue("Injected pair must be within the configured 500ms: $interval", interval in 0L..500L)
        assertTrue("First tap must not become a 300ms hold", first.up-first.down in 0L..299L)
        SystemClock.sleep(35)
    }

    private inner class EditorSession(private val activity: FastInputHostActivity) : AutoCloseable {
        fun onActivity(action: (FastInputHostActivity) -> Unit) {
            ins.runOnMainSync { action(activity) }
        }
        override fun close() {
            ins.runOnMainSync { activity.finish() }
        }
    }

    private fun launchEditor(): EditorSession {
        // Match upstream's SumireInputLifecycleDeviceTest: ActivityScenario's
        // global waitForIdleSync can stall while the real IME keeps rendering.
        shell("am start -n ${ins.targetContext.packageName}/${FastInputHostActivity::class.java.name}")
        return EditorSession(awaitResumedEditor())
    }

    private fun awaitResumedEditor(): FastInputHostActivity {
        val deadline = SystemClock.uptimeMillis() + 15000
        while (SystemClock.uptimeMillis() < deadline) {
            var host: FastInputHostActivity? = null
            ins.runOnMainSync {
                host = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<FastInputHostActivity>()
                    .firstOrNull { !it.isFinishing && !it.isDestroyed }
            }
            host?.let { return it }
            SystemClock.sleep(50)
        }
        error("Editor did not resume")
    }

    private fun text(scenario: EditorSession): String {
        var result = ""
        scenario.onActivity { result = it.editText.text.toString() }
        return result
    }

    private fun awaitLiveText(scenario: EditorSession, expected:String, label:String) {
        val deadline=SystemClock.uptimeMillis()+3000
        while(SystemClock.uptimeMillis()<deadline) {
            if(text(scenario)==expected)return
            SystemClock.sleep(25)
        }
        assertEquals(label,expected,text(scenario))
    }

    private data class LiveComposition(
        val reading: String,
        val candidateReading: String?,
        val candidateText: String?,
        val editorText: String,
    ) {
        fun matches(expectedReading: String): Boolean =
            reading == expectedReading &&
                (candidateReading == null || candidateReading == expectedReading) &&
                editorText == (candidateText ?: expectedReading)
    }

    // Same IME window lookup as the upstream instrumented tests. Call on the UI thread.
    private fun activeIme(): IMEService =
        WindowInspector.getGlobalWindowViews().asSequence().flatMap { root ->
            val view = root.findViewById<View>(R.id.suggestion_recycler_view) ?: root
            generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
        }.filterIsInstance<IMEService>().first()

    private fun field(owner: Any, name: String): Any? =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)

    private fun liveComposition(scenario: EditorSession): LiveComposition {
        lateinit var snapshot: LiveComposition
        scenario.onActivity { host ->
            val ime = activeIme()
            val reading = (field(ime, "_inputString") as StateFlow<*>).value as String
            val display = field(ime, "liveConversionDisplay")
            snapshot = LiveComposition(reading,
                display?.let { field(it, "reading") as String },
                display?.let { field(it, "text") as String },
                host.editText.text.toString())
        }
        return snapshot
    }

    private fun awaitLiveReading(scenario: EditorSession, expectedReading: String, label: String) {
        val deadline = SystemClock.uptimeMillis() + 3000
        var snapshot = liveComposition(scenario)
        while (!snapshot.matches(expectedReading) && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(25)
            snapshot = liveComposition(scenario)
        }
        assertTrue("$label expected reading=$expectedReading, observed=$snapshot",
            snapshot.matches(expectedReading))
    }

    /** Wait for the editor, the Android selection callback and Sumire's canonical preedit to agree. */
    private fun awaitPreeditBoundary(
        scenario: EditorSession, prefix: String, tail: String, moveToStart: Boolean = false
    ) {
        val expected = prefix + tail
        val caret = prefix.length
        val deadline = SystemClock.uptimeMillis() + 5000
        var observed = ""
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            scenario.onActivity { host ->
                val edit = host.editText
                val ime = activeIme()
                val reading = (field(ime, "_inputString") as StateFlow<*>).value
                val actualTail = (field(ime, "stringInTail") as AtomicReference<*>).get()
                val reported = field(ime, "cursorNativeComposingRange")
                val written = field(ime, "cursorWrittenComposing")
                val writtenCaret = written?.let { field(it, "caretOffset") }
                val writtenText = written?.let { field(it, "text") }
                val writtenStart = written?.let { field(it, "start") }
                val operation = ime.javaClass.getDeclaredMethod("cursorOperation")
                    .apply { isAccessible = true }.invoke(ime) as Enum<*>
                ready = edit.text.toString() == expected &&
                    edit.selectionStart == caret && edit.selectionEnd == caret &&
                    BaseInputConnection.getComposingSpanStart(edit.text) == 0 &&
                    BaseInputConnection.getComposingSpanEnd(edit.text) == expected.length &&
                    field(ime, "cursorNativeSelectionStart") == caret &&
                    field(ime, "cursorNativeSelectionEnd") == caret && reported == (0..expected.length) &&
                    reading == prefix && actualTail == tail && writtenText == expected &&
                    writtenStart == 0 && writtenCaret == caret && operation.name == "PREEDIT"
                observed = "editor=${edit.text} caret=${edit.selectionStart}/${edit.selectionEnd} " +
                    "IME reading=$reading tail=$actualTail range=$reported written=$written operation=$operation"
                // Move while these exact preconditions still hold on the main thread.
                if (ready && moveToStart) edit.setSelection(0)
            }
            if (ready) return
            SystemClock.sleep(20)
        }
        fail("Expected preedit '$prefix|$tail' before continuing. $observed")
    }

    private fun directionChange(rect: Rect, holdForGuide: Boolean) {
        val start = SystemClock.uptimeMillis()
        for ((action, dx, dy) in listOf(
            Triple(MotionEvent.ACTION_DOWN, 0f, 0f),
            Triple(MotionEvent.ACTION_MOVE, 0f, -rect.height().toFloat()),
            Triple(MotionEvent.ACTION_MOVE, rect.width().toFloat(), 0f),
            Triple(MotionEvent.ACTION_UP, rect.width().toFloat(), 0f))) {
            val motion = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                rect.exactCenterX() + dx, rect.exactCenterY() + dy, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            try { check(automation.injectInputEvent(motion, true)) } finally { motion.recycle() }
            SystemClock.sleep(if (holdForGuide && action == MotionEvent.ACTION_DOWN) 800 else 20)
        }
        SystemClock.sleep(250)
    }

    private fun checkTestbench(packageName: String) {
        check(packageName.endsWith(".feature.testbench") || packageName.endsWith(".preview.testbench")) {
            "Use isolated disposable emulator testbench"
        }
    }

    private fun flickView(root: View): FlickKeyboardView? {
        if (!root.isShown) return null
        if (root is FlickKeyboardView) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) {
            flickView(root.getChildAt(i))?.let { return it }
        }
        return null
    }

    // The expanded IME window can return disconnected accessibility nodes. Read the
    // actual visible key bounds in the test process and inject both taps through the OS.
    private fun dockedKeyBounds(keyboard: FlickKeyboardView, label: String): Rect? {
        // Match the layout's kana key, independently of guide labels and mode buttons.
        val keys = field(keyboard, "keyInfos") as List<*>
        return keys.asSequence().filterNotNull().mapNotNull { info ->
            val data = field(info, "keyData") as KeyData
            if (data.isSpecialKey || data.label != label) return@mapNotNull null
            val key = field(info, "view") as? AutoSizeButton ?: return@mapNotNull null
            if (!key.isShown || !key.isEnabled || !key.isLaidOut) return@mapNotNull null
            val bounds = Rect()
            if (!key.getGlobalVisibleRect(bounds) || bounds.isEmpty) return@mapNotNull null
            val origin = IntArray(2).also(key.rootView::getLocationOnScreen)
            bounds.offset(origin[0], origin[1])
            bounds
        }.singleOrNull()
    }

    private fun awaitDockedKanaKey(editor: EditorSession): Pair<FlickKeyboardView, Rect> {
        val start = SystemClock.uptimeMillis()
        val deadline = start + 15_000
        var reconnected = false
        var connected = false
        var cursorReady = false
        var layoutReady = false
        var previous: Pair<FlickKeyboardView, Rect>? = null
        var unchanged = 0
        while (SystemClock.uptimeMillis() < deadline) {
            var sample: Pair<FlickKeyboardView, Rect>? = null
            editor.onActivity { host ->
                val edit = host.editText
                val manager = host.getSystemService(InputMethodManager::class.java)
                connected = edit.isShown && edit.hasWindowFocus() && edit.hasFocus() &&
                    manager.isActive(edit) && manager.isAcceptingText
                cursorReady = false
                layoutReady = false
                if (!connected) return@onActivity
                sample = WindowInspector.getGlobalWindowViews().asSequence()
                    .filter { it.isAttachedToWindow && it.windowVisibility == View.VISIBLE }
                    .mapNotNull { it.findViewById<FlickKeyboardView>(R.id.custom_layout_default) }
                    .filter { it.isShown && it.cursorCharacterPop != null }
                    .mapNotNull { keyboard ->
                        cursorReady = true
                        layoutReady = keyboard.width > 0 && keyboard.height > 0 && keyboard.childCount > 0
                        dockedKeyBounds(keyboard, "あ")?.let { keyboard to it }
                    }.singleOrNull()
            }
            val current = sample
            unchanged = if (current != null && current == previous) unchanged + 1 else 0
            if (current != null && unchanged >= 3) return current
            // A late restartInput during IME selection can invalidate the cursor subscription.
            // Reconnect the same focused, untouched editor without tearing down its window.
            if (current == null && !reconnected && SystemClock.uptimeMillis() - start >= 5000) {
                editor.onActivity { host ->
                    if (host.editText.hasWindowFocus()) {
                        host.restartEditorInput(clearText = false)
                        reconnected = true
                    }
                }
            }
            previous = current
            SystemClock.sleep(100)
        }
        error("No stable, visible あ key (editorConnected=$connected, cursorReady=$cursorReady, " +
            "layoutReady=$layoutReady, reconnected=$reconnected, keyVisible=${previous != null}, stableSamples=$unchanged)")
    }

    // Inspect synchronously with the real input dispatch; waiting for UI idle could consume
    // the entire 280 ms animation and make a correct implementation look inactive.
    private fun glyphTexts(view: FlickKeyboardView): List<String> {
        val effect = FlickKeyboardView::class.java.getDeclaredField("inputCharacterPop")
            .apply { isAccessible = true }.get(view) ?: return emptyList()
        val entries = effect.javaClass.getDeclaredField("entries").apply { isAccessible = true }
            .get(effect) as List<*>
        return entries.map { entry ->
            val glyph = entry!!.javaClass.getDeclaredField("glyph").apply { isAccessible = true }.get(entry)
            glyph.javaClass.getDeclaredField("text").apply { isAccessible = true }.get(glyph) as String
        }
    }

    @Test fun realIme_characterPopFollowsAcceptanceAndDoesNotBlockNextInput() {
        val context = ins.targetContext
        checkTestbench(context.packageName)
        val target = "${context.packageName}/com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService"
        val oldIme = shell("settings get secure default_input_method").trim()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        try {
            check(prefs.edit()
                .putString("keyboard_order_preference", "[\"SUMIRE\"]")
                .putBoolean("save_last_used_keyboard", false)
                .putBoolean("keyboard_floating_preference", false)
                .putString("sumire_keyboard_style_preference", "sumire")
                .putString("sumire_input_method_preference", "flick")
                .putBoolean("flick_input_only_preference", true)
                .putBoolean("flick_editor_preview_preference", false)
                .putBoolean("live_conversion_preference", false)
                .putBoolean("double_tap_small_tsu_enabled", false)
                .putString("input_character_pop_position", "key")
                .putBoolean("input_character_pop_animation_preference", true).commit())
            shell("ime enable $target"); shell("ime set $target")
            launchEditor().use { editor ->
                awaitStableKeyboard()
                val rect = key("あ")
                val firstDraw = java.util.concurrent.CountDownLatch(1)
                val firstGlyphDrawn = java.util.concurrent.atomic.AtomicBoolean(false)
                var finishInputs: (() -> Unit)? = null
                ins.runOnMainSync {
                    val root = keyboardRootAt(rect)
                    val keyboard = checkNotNull(flickView(root))
                    var strokeDown = 0L
                    fun send(action: Int) {
                        val now = SystemClock.uptimeMillis()
                        if (action == MotionEvent.ACTION_DOWN) strokeDown = now
                        val location = IntArray(2).also(root::getLocationOnScreen)
                        val event = MotionEvent.obtain(strokeDown, now, action,
                            rect.exactCenterX(), rect.exactCenterY(), 0).apply {
                            source = InputDevice.SOURCE_TOUCHSCREEN
                            // Preserve screen-space rawX/rawY used by the real IME hit test,
                            // while dispatching window-local x/y (same as tapPair above).
                            offsetLocation(-location[0].toFloat(), -location[1].toFloat())
                        }
                        try { check(root.dispatchTouchEvent(event)) } finally { event.recycle() }
                    }
                    send(MotionEvent.ACTION_DOWN)
                    assertTrue(glyphTexts(keyboard).isEmpty())
                    send(MotionEvent.ACTION_CANCEL)
                    assertTrue(glyphTexts(keyboard).isEmpty())
                    val drawListener = object : android.view.ViewTreeObserver.OnDrawListener {
                        override fun onDraw() {
                            firstGlyphDrawn.set(glyphTexts(keyboard) == listOf("あ"))
                            firstDraw.countDown()
                            root.post { root.viewTreeObserver.removeOnDrawListener(this) }
                        }
                    }
                    root.viewTreeObserver.addOnDrawListener(drawListener)
                    send(MotionEvent.ACTION_DOWN); send(MotionEvent.ACTION_UP)
                    assertEquals(listOf("あ"), glyphTexts(keyboard))
                    finishInputs = {
                        send(MotionEvent.ACTION_DOWN); send(MotionEvent.ACTION_UP)
                        assertTrue(glyphTexts(keyboard).contains("あ"))
                        check(prefs.edit().putBoolean("input_character_pop_animation_preference", false).commit())
                        assertTrue(glyphTexts(keyboard).isEmpty())
                        send(MotionEvent.ACTION_DOWN); send(MotionEvent.ACTION_UP)
                        assertTrue(glyphTexts(keyboard).isEmpty())
                    }
                }
                assertTrue("first composing input must reach a draw", firstDraw.await(5, java.util.concurrent.TimeUnit.SECONDS))
                assertTrue("first glyph must survive candidate/layout updates until drawing", firstGlyphDrawn.get())
                ins.runOnMainSync { finishInputs!!() }
                awaitLiveText(editor, "あああ", "pop ON/OFF and cancel preserve exact input")
            }
        } finally {
            prefs.edit().putBoolean("input_character_pop_animation_preference", false).commit()
            if (oldIme.isNotEmpty() && oldIme != "null") shell("ime set $oldIme")
        }
    }

    @Test fun realIme_cursorPopAppearsInsideEditorOnFirstInput() {
        checkCursorPop(live = false)
    }

    @Test fun realIme_liveCursorPopDrawsEachTappedKanaOnceBesideTheCaret() {
        checkCursorPop(live = true)
    }

    private fun prepareLiveConversion() {
        // The core dictionary is published before auxiliary model loading finishes.
        // On a cold emulator the first search can block on that loader for over a second.
        // Exercise the cold conversion in a separate editor before measuring cursor feedback.
        launchEditor().use { editor ->
            awaitStableKeyboard()
            lateinit var engine: Deferred<*>
            var startup: Job? = null
            editor.onActivity {
                val ime = activeIme()
                engine = field(ime, "kanaKanjiEngineReady") as Deferred<*>
                startup = field(ime, "kanaKanjiEngineLoadJob") as? Job
            }
            runBlocking {
                withTimeout(30_000) {
                    engine.await()
                    startup?.join()
                }
            }
            tap(key("あ"))
            awaitLiveReading(editor, "あ", "first live conversion after startup")
            tap(key("さ"))
            awaitLiveReading(editor, "あさ", "live conversion after startup")
        }
    }

    private fun checkCursorPop(live: Boolean) {
        val editorColor = 0xff1565c0.toInt()
        val context = ins.targetContext
        checkTestbench(context.packageName)
        val target = "${context.packageName}/com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService"
        val oldIme = shell("settings get secure default_input_method").trim()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        try {
            check(prefs.edit()
                .putString("keyboard_order_preference", "[\"SUMIRE\"]")
                .putBoolean("save_last_used_keyboard", false)
                .putBoolean("keyboard_floating_preference", false)
                .putString("sumire_keyboard_style_preference", "sumire")
                .putString("sumire_input_method_preference", "flick")
                .putBoolean("flick_input_only_preference", true)
                .putBoolean("flick_editor_preview_preference", false)
                .putBoolean("live_conversion_preference", live)
                .putInt("live_conversion_start_length_preference", 1)
                .putBoolean("double_tap_small_tsu_enabled", false)
                .putString("input_character_pop_position", "key")
                .putString("input_character_pop_color_mode", "editor")
                .putInt("input_character_pop_cursor_gap_dp", 8)
                .putInt("input_character_pop_duration_ms", 1500)
                .putBoolean("input_character_pop_animation_preference", true).commit())
            shell("ime enable $target"); shell("ime set $target")
            if (live) prepareLiveConversion()
            fun exercise(editor: EditorSession): Long? {
                // Let the system finish switching IMEs and measuring the docked keyboard
                // before expanding the effects window. Keep this editor untouched.
                editor.onActivity {
                    // The first anchor can reflect the hint paint before the body is drawn.
                    it.editText.setHintTextColor(editorColor)
                    it.editText.setTextColor(editorColor)
                }
                awaitStableKeyboard()
                if (live) {
                    editor.onActivity {
                        val ime = activeIme()
                        assertEquals(true, field(ime, "isLiveConversionEnable"))
                        assertEquals(1, field(ime, "liveConversionStartLength"))
                    }
                }
                check(prefs.edit().putString("input_character_pop_position", "cursor_right").commit())
                val (keyboard, rect) = awaitDockedKanaKey(editor)
                assertEquals("", text(editor))
                // Observe before injecting the tap. A slow layout can keep the test thread
                // waiting until after the first animation has already finished.
                val expected = if (live) listOf("あ", "さ") else listOf("あ")
                val drawn = expected.map { CountDownLatch(1) }
                // Every new animation gets its own Paint. Subsequent frames and position
                // corrections keep the same instance, even if an entry is copied.
                val seen = mutableSetOf<Paint>()
                val failure = AtomicReference<Throwable?>()
                val timeout = AtomicReference<Long?>()
                lateinit var observer: ViewTreeObserver
                lateinit var listener: ViewTreeObserver.OnDrawListener
                editor.onActivity { activity ->
                    val root = keyboard.rootView
                    check(keyboard.isShown && keyboard.isAttachedToWindow)
                    val pop = checkNotNull(keyboard.cursorCharacterPop) { "Cursor feedback was not active before input" }
                    assertNull(field(pop, "lastTimeoutMs"))
                    val renderer = checkNotNull(field(pop, "renderer"))
                    observer = root.viewTreeObserver
                    listener = ViewTreeObserver.OnDrawListener {
                        if (failure.get() != null || (!live && seen.isNotEmpty())) return@OnDrawListener
                        try {
                            check(keyboard.cursorCharacterPop === pop) { "Cursor session changed during input" }
                            val entries = field(renderer, "entries") as List<*>
                            val fresh = entries.map { checkNotNull(field(checkNotNull(it), "glyph")) }
                                .filterNot { (field(it, "paint") as Paint) in seen }
                            val atKey = glyphTexts(keyboard)
                            if (atKey.isNotEmpty()) {
                                val waited = field(pop, "lastTimeoutMs") as? Long
                                check(waited != null && waited >= (if (live) 300L else 120L)) {
                                    "Cursor feedback fell back without reaching its deadline"
                                }
                                assertTrue("Replayed a timed-out glyph at the cursor", fresh.isEmpty())
                                assertEquals(listOf(expected[seen.size]), atKey)
                                timeout.set(waited)
                                drawn[seen.size].countDown()
                                return@OnDrawListener
                            }
                            if (fresh.isEmpty()) return@OnDrawListener
                            assertNull("Late cursor notification replayed a timed-out glyph", timeout.get())
                            check(seen.size < expected.size) { "A candidate update replayed a cursor animation" }
                            val glyph = fresh.single()
                            val paint = field(glyph, "paint") as Paint
                            val host = field(renderer, "host") as View
                            val origin = IntArray(2).also(host::getLocationOnScreen)
                            val x = origin[0] + (field(glyph, "centerX") as Float).toInt()
                            val y = origin[1] + (field(glyph, "centerY") as Float).toInt()
                            val location = IntArray(2).also(activity.editText::getLocationOnScreen)
                            val bounds = Rect(location[0], location[1], location[0] + activity.editText.width,
                                location[1] + activity.editText.height)
                            assertEquals(expected[seen.size], field(glyph, "text"))
                            if (android.os.Build.VERSION.SDK_INT >= 34) {
                                assertEquals("Cursor glyph must use the editor text color", editorColor, paint.color)
                            }
                            val edit = activity.editText
                            val caretX = location[0] + edit.totalPaddingLeft - edit.scrollX +
                                checkNotNull(edit.layout).getPrimaryHorizontal(edit.selectionEnd)
                            assertTrue("Expected the animation to the right of the caret", x > caretX)
                            val outline = field(glyph, "outline") as Paint
                            assertEquals(Paint.Style.STROKE, outline.style)
                            assertTrue(outline.strokeWidth > 0f && outline.alpha > 0)
                            assertTrue("Glyph must appear inside the editor", bounds.contains(x, y))
                            assertFalse("Glyph must not be on the key", rect.contains(x, y))
                            seen.add(paint)
                            drawn[seen.size - 1].countDown()
                        } catch (t: Throwable) {
                            failure.set(t)
                            drawn.forEach { it.countDown() }
                        }
                    }
                    observer.addOnDrawListener(listener)
                }
                try {
                    for ((index, label) in expected.withIndex()) {
                        var targetRect = rect
                        if (index > 0) editor.onActivity {
                            targetRect = checkNotNull(dockedKeyBounds(keyboard, label))
                        }
                        tap(targetRect)
                        if (live) {
                            awaitLiveReading(editor, expected.take(index + 1).joinToString(""), "live cursor feedback")
                        } else {
                            awaitLiveText(editor, "あ", "cursor feedback must preserve the first input")
                        }
                        assertTrue("No cursor animation for $label", drawn[index].await(2, TimeUnit.SECONDS))
                        failure.get()?.let { throw it }
                        timeout.get()?.let { waited ->
                            SystemClock.sleep(600)
                            failure.get()?.let { throw it }
                            return waited
                        }
                    }
                    if (live) {
                        SystemClock.sleep(600)
                        assertTrue("Late candidates must keep the reading", liveComposition(editor).matches("あさ"))
                        failure.get()?.let { throw it }
                    }
                } finally {
                    ins.runOnMainSync { if (observer.isAlive) observer.removeOnDrawListener(listener) }
                }
                if (!live) {
                    tap(rect)
                    awaitLiveText(editor, "ああ", "an active cursor animation must allow the next input")
                }
                return null
            }
            // A busy emulator can delay both layout and cursor IPC past the real deadline.
            // Validate the fallback, then require a complete, uninterrupted cursor sequence
            // in a fresh empty editor. Never retry a missing glyph or a failed assertion.
            val timeouts = mutableListOf<Long>()
            repeat(3) {
                check(prefs.edit().putString("input_character_pop_position", "key").commit())
                val waited = launchEditor().use { editor -> exercise(editor) } ?: return
                timeouts.add(waited)
                android.util.Log.i("SmallTsuTest", "Cursor position timed out after ${waited}ms, live=$live")
            }
            fail("No complete cursor sequence in three editors, live=$live, waits (ms)=$timeouts")
        } finally {
            prefs.edit().putBoolean("input_character_pop_animation_preference", false)
                .putBoolean("live_conversion_preference", false).remove("live_conversion_start_length_preference")
                .remove("input_character_pop_color_mode").remove("input_character_pop_cursor_gap_dp")
                .remove("input_character_pop_position").remove("input_character_pop_duration_ms").commit()
            if (oldIme.isNotEmpty() && oldIme != "null") shell("ime set $oldIme")
        }
    }

    @Test fun realIme_stageModesKeepInputAndSmallTsuWithIndependentRouting() {
        val context = ins.targetContext
        checkTestbench(context.packageName)
        val target = "${context.packageName}/com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService"
        val oldIme = shell("settings get secure default_input_method").trim()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        data class Case(val stage: Boolean, val master: Boolean, val suppress: Boolean, val mode: String)
        val cases = listOf(Case(false, true, true, "application"), Case(true, false, true, "application")) +
            listOf(false, true).flatMap { suppress -> listOf("application", "composite", "off").map {
                Case(true, true, suppress, it)
            } }
        try {
            shell("ime enable $target"); shell("ime set $target")
            for (independent in listOf(false, true)) for (case in cases) {
                check(prefs.edit()
                    .putString("keyboard_order_preference", "[\"SUMIRE\"]")
                    .putBoolean("save_last_used_keyboard", false)
                    .putBoolean("keyboard_floating_preference", false)
                    .putBoolean("flick_input_only_preference", true)
                    .putString("sumire_keyboard_style_preference", "sumire")
                    .putString("sumire_input_method_preference", "flick")
                    .putBoolean("live_conversion_preference", false)
                    .putBoolean("flick_editor_preview_preference", true)
                    .putBoolean("double_tap_small_tsu_enabled", true)
                    .putInt("double_tap_small_tsu_interval", 500)
                    .putBoolean("independent_multi_touch_preference", independent)
                    .putBoolean(CustomHapticPreferences.KEY_STAGE_ENABLED, case.stage)
                    .putBoolean(CustomHapticPreferences.KEY_VIBRATION_ENABLED, case.master)
                    .putBoolean(CustomHapticPreferences.KEY_STAGE_SUPPRESSION, case.suppress)
                    .putString(CustomHapticPreferences.KEY_STAGE_CHANGE_MODE, case.mode)
                    .putInt(CustomHapticPreferences.KEY_STAGE_DELAY_MS, 200).commit())
                launchEditor().use { scenario ->
                    awaitStableKeyboard()
                    val a = key("あ")
                    directionChange(a, holdForGuide = false)
                    assertEquals("$case independent=$independent direction", "え", text(scenario))
                    directionChange(a, holdForGuide = true)
                    assertEquals("$case independent=$independent guide", "ええ", text(scenario))
                    tapPair(key("た"), flickSecond = true)
                    assertEquals("$case independent=$independent small-tsu", "ええっち", text(scenario))
                    SystemClock.sleep(250)
                    assertEquals("no delayed input", "ええっち", text(scenario))
                }
                android.util.Log.i("FlickStageTest", "PASS $case independent=$independent")
            }
        } finally {
            // Leave the pre-existing 20-case suite at its baseline configuration.
            prefs.edit().putBoolean(CustomHapticPreferences.KEY_STAGE_ENABLED, false)
                .putBoolean(CustomHapticPreferences.KEY_VIBRATION_ENABLED, true)
                .putBoolean("independent_multi_touch_preference", false).commit()
            if (oldIme.isNotEmpty() && oldIme != "null") shell("ime set $oldIme")
        }
    }

    @Test fun realImeAndEditor_doubleTapAcrossKanaSurfaces() = runBlocking {
        val context=ins.targetContext
        checkTestbench(context.packageName)
        val target="${context.packageName}/com.kazumaproject.markdownhelperkeyboard.ime_service.IMEService"
        val oldIme=shell("settings get secure default_input_method").trim()
        val prefs=PreferenceManager.getDefaultSharedPreferences(context)
        val db=AppModule.providesLearnDatabase(context)
        val repository=KeyboardRepository(db.keyboardLayoutDao())
        automation.serviceInfo=automation.serviceInfo.apply {
            flags=flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        val editor=KeyboardEditorViewModel(repository)
        editor.applyTemplate(KeyboardDefaultLayouts.createFlickKanaTemplateLayout(isDefaultKey=true))
        repository.saveLayout(editor.uiState.value.layout,"Small tsu device test",null)
        try {
            shell("ime enable $target");shell("ime set $target")
            val cases=listOf(Triple("TENKEY","default",false),Triple("CUSTOM","default",false),
                Triple("TENKEY","default",true),Triple("CUSTOM","default",true)) +
                listOf("default","circle","sumire","second-flick","free-popup","center-guide-flick")
                    .map { Triple("SUMIRE",it,false) }
            val failures=mutableListOf<String>()
            for((surface,style,floating) in cases) for(preview in listOf(false,true)) {
                try {
                check(prefs.edit().putString("keyboard_order_preference","[\"$surface\"]")
                    .putBoolean("save_last_used_keyboard",false)
                    .putBoolean("keyboard_floating_preference",floating)
                    .putBoolean("flick_input_only_preference",true)
                    .putString("sumire_keyboard_style_preference",style)
                    .putString("sumire_input_method_preference","flick")
                    .putBoolean("live_conversion_preference",false)
                    .putBoolean("flick_editor_preview_preference",preview)
                    .putBoolean("double_tap_small_tsu_enabled",true)
                    .putInt("double_tap_small_tsu_interval",500).commit())
                // Exercise the same two real strokes and editor move with the feature OFF and ON.
                for (enabled in listOf(false, true)) {
                    check(prefs.edit().putBoolean("double_tap_small_tsu_enabled", enabled).commit())
                    launchEditor().use { scenario ->
                        awaitStableKeyboard()
                        val a = key("あ")
                        val ka = key("か")
                        tap(a)
                        tap(ka)
                        awaitPreeditBoundary(scenario, prefix = "あか", tail = "", moveToStart = true)
                        awaitPreeditBoundary(scenario, prefix = "", tail = "あか")
                        tap(ka)
                        awaitLiveText(scenario, "かあか", "external caret insertion: enabled=$enabled $surface/$style")
                    }
                }
                launchEditor().use { scenario ->
                    android.util.Log.i("SmallTsuTest","surface=$surface style=$style floating=$floating preview=$preview")
                    awaitStableKeyboard()
                    val ka=key("か");val ta=key("た");val a=key("あ")
                    tap(ka);assertEquals("first immediate $surface preview=$preview","か",text(scenario))
                    // Keep the immediate first-input assertion independent of the timed
                    // pair: ActivityScenario/UiAutomation round trips can exceed 500ms.
                    SystemClock.sleep(550)
                    tapPair(ka);assertEquals("pair after a pause $surface preview=$preview","かっか",text(scenario))
                    tapPair(ka);assertEquals("two nonoverlapping pairs $surface preview=$preview","かっかっか",text(scenario))
                    tap(a);tapPair(ta,flickSecond=true)
                    assertEquals("flick $surface preview=$preview","かっかっかあっち",text(scenario))
                }
                // Allow a live display update between taps, then append a different key.
                // The existing live conversion display is asynchronous; wait for that
                // result, while the non-live cases above still assert immediate input.
                check(prefs.edit().putBoolean("live_conversion_preference",true).commit())
                launchEditor().use { scenario ->
                    awaitStableKeyboard()
                    val ka=key("か")
                    tapPair(ka,gapMillis=200)
                    SystemClock.sleep(600)
                    awaitLiveReading(scenario, "っか", "live pair $surface/$style floating=$floating preview=$preview")
                    tap(key("あ"))
                    awaitLiveReading(scenario, "っかあ", "live append $surface/$style floating=$floating preview=$preview")
                    SystemClock.sleep(600)
                    val late = liveComposition(scenario)
                    assertTrue("late candidates must preserve the full reading and its display: $late", late.matches("っかあ"))
                }
                android.util.Log.i("SmallTsuTest","PASS $surface/$style floating=$floating preview=$preview")
                } catch(failure:AssertionError) {
                    val label="$surface/$style floating=$floating preview=$preview: ${failure.message}"
                    failures.add(label)
                    android.util.Log.e("SmallTsuTest",label,failure)
                }
            }
            assertTrue(failures.joinToString("\n"),failures.isEmpty())
        } finally {
            if(oldIme.isNotEmpty() && oldIme!="null") shell("ime set $oldIme")
            db.close()
        }
    }
}
