package com.kazumaproject.custom_keyboard.feedback

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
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
    private var liveRevision: Long? = null
    private var writtenRevision: Long? = null
    private var liveWrite: CursorCharacterPop.LiveComposition? = null

    private fun write(text: String, start: Int? = 0, offset: Int = text.length, converted: Boolean = true) {
        writtenRevision = liveRevision
        liveWrite = CursorCharacterPop.LiveComposition(start, text, offset, converted)
    }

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

    @Test fun colorsHandleBothKeyboardPolaritiesGlassAndUnavailableEditorData() {
        val dark = 0xff172637.toInt()
        val light = 0xffe6faff.toInt()
        val glass = 0x18172637
        val whiteOnBlue = CursorPopColors(light, dark)
        val blueOnWhite = CursorPopColors(dark, light)
        fun resolve(mode: PopColorMode, night: Boolean = false, editor: Int? = null,
                    text: Int = light, bg: Int? = glass) =
            CursorPopColors.resolve(mode, night, editor, text, bg)
        assertEquals(whiteOnBlue, resolve(PopColorMode.KEYBOARD, editor = Color.RED))
        assertEquals(blueOnWhite, resolve(PopColorMode.INVERTED, night = true))
        assertEquals(blueOnWhite, resolve(PopColorMode.AUTO))
        assertEquals(whiteOnBlue, resolve(PopColorMode.AUTO, night = true))
        assertEquals(blueOnWhite, resolve(PopColorMode.AUTO, text = dark, bg = light))
        assertEquals(whiteOnBlue, resolve(PopColorMode.AUTO, night = true, text = dark, bg = light))
        assertEquals(blueOnWhite, resolve(PopColorMode.EDITOR))
        assertEquals(whiteOnBlue, resolve(PopColorMode.EDITOR, night = true, editor = Color.TRANSPARENT))
        assertEquals(CursorPopColors(Color.BLUE, Color.WHITE), resolve(PopColorMode.EDITOR, editor = Color.BLUE))
        assertEquals(CursorPopColors(Color.WHITE, Color.BLACK), resolve(PopColorMode.EDITOR, editor = Color.WHITE))
        val day = CursorPopColors(Color.BLACK, Color.WHITE)
        val night = CursorPopColors(Color.WHITE, Color.BLACK)
        assertEquals(day, resolve(PopColorMode.SYSTEM, editor = Color.WHITE))
        assertEquals(night, resolve(PopColorMode.SYSTEM, night = true))
        assertEquals(day, resolve(PopColorMode.EDITOR, bg = Color.WHITE))
        assertEquals(night, resolve(PopColorMode.AUTO, night = true, bg = light))
        assertEquals(day, resolve(PopColorMode.AUTO, bg = null))
        assertEquals(CursorPopColors(light, Color.BLACK), resolve(PopColorMode.KEYBOARD, bg = light))
    }

    @Test fun outlinesUseTheCapturedSettingsFadeWithTheFillAndLeaveNoInkAtZero() = harness { key, cursor ->
        key.settings = key.settings.copy(colorMode = PopColorMode.KEYBOARD,
            outlineWidthTenthsDp = 16, outlineBlurTenthsDp = 12, outlineOpacityPercent = 60)
        accept(key, cursor, "A")()
        key.settings = key.settings.copy(outlineWidthTenthsDp = 0)
        cursor.update(anchor(1).build(), marker)
        val glyph = cursor.activeGlyphs.single()
        val outline = checkNotNull(glyph.outline)
        assertEquals(Paint.Style.STROKE, outline.style)
        assertEquals(153, outline.alpha)
        assertEquals(Color.WHITE, outline.color or Color.BLACK)
        assertEquals(Color.BLACK, glyph.paint.color)
        val originalWidth = outline.strokeWidth
        val bitmap = Bitmap.createBitmap(240, 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        fun draw(item: InputCharacterPopGlyph, alpha: Float): IntArray {
            bitmap.eraseColor(Color.TRANSPARENT)
            item.draw(canvas, 1.8f, alpha)
            return IntArray(bitmap.width * bitmap.height).also {
                bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            }
        }
        val full = draw(glyph, 1f)
        val noOutline = draw(glyph.copy(outline = null), 1f)
        assertTrue(full.indices.any { Color.alpha(full[it]) > Color.alpha(noOutline[it]) })
        val sharp = draw(glyph.copy(outline = Paint(outline).apply { clearShadowLayer() }, outlineBlurPx = 0f), 1f)
        assertTrue(full.indices.any { Color.alpha(full[it]) > Color.alpha(sharp[it]) })
        assertTrue(draw(glyph, .05f).maxOf { Color.alpha(it) } < 40)
        assertTrue(draw(glyph, 0f).all { Color.alpha(it) == 0 })
        assertArrayEquals(full, draw(glyph, 1f))
        assertEquals(originalWidth, outline.strokeWidth, 0f)
        assertEquals(153, outline.alpha)
        accept(key, cursor)()
        cursor.update(anchor(1).build(), marker)
        assertNull(cursor.activeGlyphs.last().outline)
        key.settings = key.settings.copy(outlineWidthTenthsDp = 10, outlineOpacityPercent = 0)
        accept(key, cursor)()
        cursor.update(anchor(1).build(), marker)
        assertNull(cursor.activeGlyphs.last().outline)
    }

    @Test fun cursorRightUsesScreenCaretEvenAfterWrapAndKeepsEarlierBoundsSeparate() = harness { key, cursor ->
        key.settings = key.settings.copy(cursorRight = true, cursorGapDp = 0, outlineWidthTenthsDp = 0)
        accept(key, cursor)()
        accept(key, cursor)()
        val reply = anchor(2)
            .addCharacterBounds(0, 2f, 10f, 22f, 40f, visible)
            .addCharacterBounds(1, 22f, 10f, 42f, 40f, visible).build()
        val wrapped = marker.copy(x = 100f, top = 112f, bottom = 148f, isRtl = true)
        cursor.update(reply, wrapped)
        val (first, last) = cursor.activeGlyphs
        assertTrue(first.centerX > 62f)
        assertEquals(85f, first.centerY, .01f)
        assertTrue(last.centerX > wrapped.x)
        assertEquals(130f, last.centerY, .01f)
        assertEquals(last.centerX - wrapped.x, first.centerX - 62f, .01f)
        assertEquals(0, key.activeCount)
        key.settings = key.settings.copy(cursorGapDp = 12)
        accept(key, cursor)()
        cursor.update(anchor(1).build(), wrapped)
        assertTrue(cursor.activeGlyphs.last().centerX > last.centerX)
        idle(100)
        assertSame(last, cursor.activeGlyphs[1])
    }

    @Test fun cursorRightReducesGapThenChangesSideWithoutClipping() {
        assertEquals(66f, CursorCharacterPop.sideCenter(50f, 100f, 10f, 6f), 0f)
        assertEquals(90f, CursorCharacterPop.sideCenter(78f, 100f, 10f, 6f), 0f)
        assertEquals(80f, CursorCharacterPop.sideCenter(96f, 100f, 10f, 6f), 0f)
        assertEquals(10f, CursorCharacterPop.sideCenter(24f, 26f, 10f, 30f), 0f)
        assertEquals(50f, CursorCharacterPop.sideCenter(40f, 100f, 55f, 6f), 0f)
    }

    @Test fun cursorRightRejectsOffscreenMarkersAndKeepsKeyPaintOnFallback() = harness { key, cursor ->
        key.settings = key.settings.copy(cursorRight = true, colorMode = PopColorMode.INVERTED)
        for (m in listOf(null, marker.copy(x = -1f), marker.copy(x = Float.NaN))) {
            accept(key, cursor)()
            cursor.update(anchor(1).build(), m)
        }
        assertTrue(cursor.activeGlyphs.isEmpty())
        assertEquals(3, key.activeCount)
        key.activeGlyphs.forEach {
            assertNull(it.outline)
            assertEquals(Color.BLACK, it.paint.color)
        }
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

    @Test fun liveConversionUsesTheLastDisplayedCharacterButDrawsTheAcceptedKanaOnce() = harness { key, cursor ->
        key.settings = key.settings.copy(durationMs = 600)
        selection = 7
        liveRevision = 3
        accept(key, cursor, "う")()
        // "きょ" -> "今日" leaves the editor caret unchanged. A previous anchor can race the write.
        val old = anchor(7).setComposingText(5, "きょ").build()
        cursor.update(old, marker)
        write("今日", start = 5)
        cursor.update(old, marker)
        assertTrue(cursor.activeGlyphs.isEmpty())
        assertEquals(0, key.activeCount)
        val converted = anchor(7).setComposingText(5, "今日")
            .addCharacterBounds(5, 0f, 0f, 20f, 30f, visible)
            .addCharacterBounds(6, 20f, 0f, 40f, 30f, visible).build()
        cursor.update(converted, marker)
        val glyph = cursor.activeGlyphs.single()
        assertEquals("う", glyph.text)
        assertEquals(70f, glyph.centerX, .01f)
        write("京", start = 5)
        cursor.update(anchor(6).setComposingText(5, "京").build(), marker)
        idle(350)
        assertSame(glyph, cursor.activeGlyphs.single())
        assertEquals(0, key.activeCount)
    }

    @Test fun liveRightFollowsBackwardAndForwardMovesIncludingMarkerOnlyEditors() = harness { key, cursor ->
        key.settings = key.settings.copy(cursorRight = true)
        selection = 3
        liveRevision = 4
        accept(key, cursor, "ん")()
        write("日本")
        cursor.update(anchor(2).setComposingText(0, "日本").build(), marker)
        assertTrue(cursor.activeGlyphs.single().centerX > marker.x)
        selection = 2
        liveRevision = 5
        accept(key, cursor, "ご")()
        write("日本語です")
        cursor.update(anchor(4).build(), marker)
        assertEquals(1, cursor.activeGlyphs.size)
        cursor.update(anchor(5).build(), marker.copy(x = 110f))
        assertEquals(listOf("ん", "ご"), cursor.activeGlyphs.map { it.text })
        assertTrue(cursor.activeGlyphs.last().centerX > 110f)
        assertEquals(0, key.activeCount)
    }

    @Test fun liveAnchorsRequireCurrentRevisionMatchingTextStartAndCaret() = harness { key, cursor ->
        liveRevision = 1
        write("朝")
        liveRevision = 3
        accept(key, cursor, "さ")()
        val actual = anchor(1).setComposingText(0, "朝").build()
        cursor.update(actual, marker)
        write("朝")
        cursor.update(anchor(2).setComposingText(1, "朝").build(), marker)
        cursor.update(anchor(1).setComposingText(0, "麻").build(), marker)
        cursor.update(anchor(2).setComposingText(0, "朝").build(), marker)
        assertTrue(cursor.activeGlyphs.isEmpty())
        assertEquals(0, key.activeCount)
        cursor.update(actual, marker)
        assertEquals("さ", cursor.activeGlyphs.single().text)
    }

    @Test fun liveFirstWriteCanLearnItsStartAndIgnoresTheUnchangedTail() = harness { key, cursor ->
        liveRevision = 1
        selection = -1
        accept(key, cursor, "し")()
        write("𠮷あ", start = null, offset = 2)
        val info = anchor(6).setComposingText(4, "𠮷あ")
            .addCharacterBounds(4, 0f, 0f, 20f, 30f, visible)
            .addCharacterBounds(6, 20f, 0f, 40f, 30f, visible).build()
        cursor.update(info, null)
        assertEquals("し", cursor.activeGlyphs.single().text)
        assertEquals(50f, cursor.activeGlyphs.single().centerX, .01f)
    }

    @Test fun coalescedLiveCandidateOwnsOnlyTheLastCaretAndRawLettersKeepTheirBounds() = harness { key, cursor ->
        liveRevision = 1
        accept(key, cursor, "あ")()
        liveRevision = 2
        accept(key, cursor, "さ")()
        write("朝")
        cursor.update(anchor(1).setComposingText(0, "朝").build(), marker)
        assertEquals(listOf("あ"), key.activeGlyphs.map { it.text })
        assertEquals(listOf("さ"), cursor.activeGlyphs.map { it.text })
        liveRevision = 3
        accept(key, cursor, "は")()
        liveRevision = 4
        accept(key, cursor, "な")()
        write("はな", converted = false)
        cursor.update(anchor(2).setComposingText(0, "はな")
            .addCharacterBounds(0, 0f, 0f, 20f, 30f, visible).build(), marker)
        assertEquals(listOf("さ", "は", "な"), cursor.activeGlyphs.map { it.text })
        assertEquals(50f, cursor.activeGlyphs[1].centerX, .01f)
        assertEquals(1, key.activeCount)
    }

    @Test fun liveSearchCanOutlastOrdinaryTimeoutButLateWritesNeverReplay() = harness { key, cursor ->
        key.settings = key.settings.copy(durationMs = 600)
        liveRevision = 1
        accept(key, cursor, "ひ")()
        idle(160)
        assertEquals(0, key.activeCount)
        write("日")
        cursor.update(anchor(1).setComposingText(0, "日").build(), marker)
        assertEquals("ひ", cursor.activeGlyphs.single().text)
        assertNull(cursor.lastTimeoutMs)
        liveRevision = 2
        accept(key, cursor, "と")()
        idle(320)
        assertTrue(checkNotNull(cursor.lastTimeoutMs) in 300L..320L)
        write("人")
        cursor.update(anchor(1).setComposingText(0, "人").build(), marker)
        assertEquals(listOf("と"), key.activeGlyphs.map { it.text })
        assertEquals(listOf("ひ"), cursor.activeGlyphs.map { it.text })
    }

    @Test fun writtenLiveCandidateCanWaitForTheNextEditorLayout() = harness { key, cursor ->
        liveRevision = 1
        accept(key, cursor, "う")()
        idle(275)
        write("今日")
        idle(95)
        assertEquals(0, key.activeCount)
        cursor.update(anchor(2).setComposingText(0, "今日").build(), marker)
        idle(60)
        assertEquals("う", cursor.activeGlyphs.single().text)
        assertEquals(0, key.activeCount)
    }

    @Test fun staleWriteGetsNoExtraWaitAndMismatchedAnchorsCannotRenewIt() = harness { key, cursor ->
        key.settings = key.settings.copy(durationMs = 1000)
        liveRevision = 1
        write("木")
        liveRevision = 2
        accept(key, cursor, "の")()
        idle(301)
        assertEquals(listOf("の"), key.activeGlyphs.map { it.text })
        liveRevision = 3
        accept(key, cursor, "う")()
        write("昨日")
        idle(310)
        cursor.update(anchor(1).setComposingText(0, "木").build(), marker)
        idle(100)
        assertEquals(1, key.activeCount)
        idle(11)
        cursor.update(anchor(2).setComposingText(0, "昨日").build(), marker)
        assertEquals(listOf("の", "う"), key.activeGlyphs.map { it.text })
        assertTrue(cursor.activeGlyphs.isEmpty())
    }

    @Test fun leavingLiveConversionPreservesOrdinaryChecksAndItsShortTimeout() = harness { key, cursor ->
        liveRevision = 1
        accept(key, cursor, "よ")()
        liveRevision = null
        accept(key, cursor, "る")()
        assertEquals(listOf("よ"), key.activeGlyphs.map { it.text })
        cursor.update(anchor(1).setComposingText(0, "夜").build(), marker)
        assertTrue(cursor.activeGlyphs.isEmpty())
        assertEquals(listOf("よ", "る"), key.activeGlyphs.map { it.text })
        accept(key, cursor, "は")()
        idle(130)
        assertEquals(3, key.activeCount)
    }

    @Test fun liveFallbackRespectsKeyRebuildsAndEditorChanges() = harness { key, cursor ->
        liveRevision = 1
        accept(key, cursor, "か")()
        key.clear()
        idle(320)
        assertEquals(0, key.activeCount)
        liveRevision = 2
        accept(key, cursor, "み")()
        cursor.close()
        write("紙")
        cursor.update(anchor(1).setComposingText(0, "紙").build(), marker)
        idle(320)
        assertTrue(cursor.activeGlyphs.isEmpty())
        assertEquals(0, key.activeCount)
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
        val cursor = CursorCharacterPop(owner.rootView, { liveRevision }, { revision ->
            liveWrite?.takeIf { revision == writtenRevision && revision == liveRevision }
        }) { selection }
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
