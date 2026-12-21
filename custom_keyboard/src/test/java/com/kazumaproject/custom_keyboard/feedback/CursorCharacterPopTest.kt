package com.kazumaproject.custom_keyboard.feedback

import android.app.Activity
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Looper
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.TextAppearanceInfo
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CursorCharacterPopTest {
    private val visible = CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION
    private val marker = CursorCharacterPop.Marker(150f, 70f, 110f, false)
    private var selection = 0
    private fun anchor(end: Int) = CursorAnchorInfo.Builder()
        .setMatrix(Matrix().apply { setTranslate(40f, 60f) })
        .setSelectionRange(end, end)

    private fun accept(key: InputCharacterPop, cursor: CursorCharacterPop, text: String = "あ"): () -> Unit =
        key.prepare(cursor) {
            InputCharacterPopGlyph(text, Paint().apply { textSize = 30f }, 12f, 24f, 0f, 0f, 1f, 1f)
        }!!

    @Test
    @Config(sdk = [34, 35])
    fun editorColorIsCapturedPerGlyphWithoutRecoloringTheKey() = harness { key, cursor ->
        val source = Paint().apply { textSize = 30f; color = Color.WHITE }
        fun input(color: Int?, caret: CursorCharacterPop.Marker? = marker) {
            key.prepare(cursor) {
                InputCharacterPopGlyph("あ", source, 12f, 24f, 0f, 0f, 1f, 1f)
            }!!.invoke()
            val info = anchor(++selection)
            if (color != null) {
                info.setTextAppearanceInfo(TextAppearanceInfo.Builder().setTextColor(color).build())
            }
            cursor.update(info.build(), caret)
        }
        input(Color.BLACK)
        input(Color.BLUE)
        input(null)
        input(Color.TRANSPARENT)
        input(Color.RED, caret = null)
        key.settings = key.settings.copy(colorMode = PopColorMode.KEYBOARD)
        input(Color.RED)
        assertEquals(listOf(Color.BLACK, Color.BLUE, Color.BLACK, Color.BLACK, Color.WHITE),
            cursor.activeGlyphs.map { it.paint.color })
        assertEquals(Color.WHITE, source.color)
        assertEquals(Color.WHITE, key.activeGlyphs.single().paint.color)
    }

    @Test fun onlyAcceptedInputPlaysOnceAtMappedBoundsAndStaysThere() = harness { key, cursor ->
        val play = accept(key, cursor)
        val info = anchor(1).setComposingText(0, "あ").addCharacterBounds(0, 2f, 10f, 22f, 40f, visible).build()
        cursor.update(info, marker)
        assertTrue(cursor.activeGlyphs.isEmpty())
        play()
        play()
        cursor.update(anchor(0).build(), marker)
        assertTrue(cursor.activeGlyphs.isEmpty())
        cursor.update(info, marker)
        cursor.update(anchor(2).build(), marker)
        val glyph = cursor.activeGlyphs.single()
        assertEquals(52f, glyph.centerX, .01f)
        assertEquals(85f, glyph.centerY, .01f)
        idle(140)
        assertSame(glyph, cursor.activeGlyphs.single())
        assertEquals(0, key.activeCount)
    }

    @Test fun coalescedUpdateMatchesUtf16OffsetsAndDoesNotReuseTheLastCaret() = harness { key, cursor ->
        selection = 3
        accept(key, cursor, "😀")()
        accept(key, cursor, "か")()
        accept(key, cursor, "き")()
        cursor.update(anchor(7).setComposingText(3, "😀かき")
            .addCharacterBounds(3, 0f, 0f, 32f, 40f, visible).build(), marker)
        assertEquals(listOf("😀", "き"), cursor.activeGlyphs.map { it.text })
        assertEquals(56f, cursor.activeGlyphs.first().centerX, .01f)
        assertTrue(cursor.activeGlyphs.last().centerX < marker.x)
        assertEquals(90f, cursor.activeGlyphs.last().centerY, .01f)
        assertEquals("か", key.activeGlyphs.single().text)
    }

    @Test fun rtlMarkerOffsetsTowardTheRightAndMissingMarkerFallsBackOnce() = harness { key, cursor ->
        accept(key, cursor)()
        cursor.update(anchor(1).build(), marker.copy(isRtl = true))
        assertTrue(cursor.activeGlyphs.single().centerX > marker.x)
        selection = 1
        accept(key, cursor)()
        cursor.update(anchor(2).build(), null)
        assertEquals(12f, key.activeGlyphs.single().centerX, 0f)
        idle(150)
        assertEquals(1, key.activeCount)
    }

    @Test fun invalidStaleAndInvisibleGeometryNeverShowsAtTheCursor() = harness { key, cursor ->
        val invisible = CursorAnchorInfo.FLAG_HAS_INVISIBLE_REGION
        val cases = listOf(
            anchor(1).setComposingText(0, "い").build() to marker,
            anchor(1).addCharacterBounds(0, 1f, 2f, 20f, 40f, invisible).build() to marker,
            anchor(1).addCharacterBounds(0, -100f, 2f, -90f, 40f, visible).build() to marker,
            anchor(1).build() to marker.copy(x = Float.NaN),
            anchor(1).build() to marker.copy(bottom = 70f),
        )
        for ((info, caret) in cases) {
            accept(key, cursor)()
            cursor.update(info, caret)
        }
        assertEquals(cases.size, key.activeCount)
        assertTrue(cursor.activeGlyphs.isEmpty())
    }

    @Test fun timeoutIsBoundedAndLateRepliesDoNotDuplicateTheAnimation() = harness { key, cursor ->
        accept(key, cursor)()
        cursor.update(null, null)
        idle(80)
        assertEquals(0, key.activeCount)
        idle(50)
        assertEquals(1, key.activeCount)
        cursor.update(anchor(1).build(), marker)
        assertTrue(cursor.activeGlyphs.isEmpty())
        assertEquals(1, key.activeCount)
    }

    @Test fun queuedFirstAnchorSurvivesASlowLayoutBeforeTheTimeoutRuns() = harness { key, cursor ->
        accept(key, cursor)()
        val info = anchor(1).setComposingText(0, "あ")
            .addCharacterBounds(0, 2f, 10f, 22f, 40f, visible).build()
        // Move the clock without processing the main queue, as during a slow first draw.
        ShadowSystemClock.advanceBy(Duration.ofMillis(310))
        cursor.update(info, marker)
        idle(200)
        assertEquals(52f, cursor.activeGlyphs.single().centerX, .01f)
        assertEquals(0, key.activeCount)
    }

    @Test fun overdueTimeoutAllowsTheQueuedAnchorToRunFirst() = harness { key, cursor ->
        accept(key, cursor)()
        ShadowSystemClock.advanceBy(Duration.ofMillis(310))
        shadowOf(Looper.getMainLooper()).idle()
        idle(16)
        cursor.update(anchor(1).build(), marker)
        idle(200)
        assertEquals(1, cursor.activeGlyphs.size)
        assertEquals(0, key.activeCount)
    }

    @Test fun stalledMainQueueCannotKeepExtendingTheWait() = harness { key, cursor ->
        accept(key, cursor)()
        ShadowSystemClock.advanceBy(Duration.ofMillis(310))
        shadowOf(Looper.getMainLooper()).idle()
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        cursor.update(anchor(1).build(), marker)
        idle(100)
        assertTrue(cursor.activeGlyphs.isEmpty())
        assertEquals(1, key.activeCount)
    }

    @Test fun oneStallDoesNotAddAnotherGracePeriodForEachQueuedLetter() = harness { key, cursor ->
        accept(key, cursor)()
        idle(20)
        accept(key, cursor, "い")()
        ShadowSystemClock.advanceBy(Duration.ofMillis(310))
        shadowOf(Looper.getMainLooper()).idle()
        idle(50)
        assertEquals(listOf("あ", "い"), key.activeGlyphs.map { it.text })
        cursor.update(anchor(2).build(), marker)
        assertTrue(cursor.activeGlyphs.isEmpty())
    }

    @Test fun veryOldReplyIsDiscardedEvenWhenTheTimeoutCouldNotRun() = harness { key, cursor ->
        accept(key, cursor)()
        ShadowSystemClock.advanceBy(Duration.ofMillis(501))
        cursor.update(anchor(1).build(), marker)
        idle(100)
        assertTrue(cursor.activeGlyphs.isEmpty())
        assertEquals(1, key.activeCount)
    }

    @Test fun closingAnEditorCancelsActivePendingAndDeferredEffects() = harness { key, cursor ->
        accept(key, cursor)()
        cursor.update(anchor(1).build(), marker)
        assertEquals(1, cursor.activeGlyphs.size)
        accept(key, cursor)()
        val late = accept(key, cursor)
        cursor.close()
        late()
        cursor.update(anchor(2).build(), marker)
        idle(150)
        assertTrue(cursor.activeGlyphs.isEmpty())
        assertEquals(0, key.activeCount)
    }

    @Test fun rejectedSubscriptionPlaysTheQueuedGlyphAtTheKeyOnce() = harness { key, cursor ->
        accept(key, cursor)()
        cursor.unavailable()
        assertEquals(1, key.activeCount)
        idle(150)
        assertEquals(1, key.activeCount)
        assertTrue(cursor.activeGlyphs.isEmpty())
    }

    @Test fun missingSelectionUsesTheKeyWithoutWaiting() = harness { key, cursor ->
        selection = -1
        accept(key, cursor)()
        assertEquals(1, key.activeCount)
        assertTrue(cursor.activeGlyphs.isEmpty())
    }

    @Test fun keyModeNeverWaitsForCursorGeometry() = harness { key, cursor ->
        key.settings = InputCharacterPopSettings()
        accept(key, cursor)()
        assertEquals(1, key.activeCount)
        cursor.update(anchor(1).build(), marker)
        assertTrue(cursor.activeGlyphs.isEmpty())
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun harness(block: (InputCharacterPop, CursorCharacterPop) -> Unit) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val owner = TextView(activity.get()).apply { text = "あ" }
        activity.get().setContentView(owner)
        idle(100)
        // Keep frame delivery on the paused clock while advancing the anchor deadline.
        ShadowChoreographer.setPaused(true)
        val key = InputCharacterPop(owner).apply {
            enabled = true
            settings = InputCharacterPopSettings(atCursor = true)
        }
        val cursor = CursorCharacterPop(owner.rootView) { selection }
        try {
            block(key, cursor)
        } finally {
            cursor.close()
            key.clear()
            ShadowChoreographer.setPaused(false)
            activity.pause().stop().destroy()
        }
    }
}
