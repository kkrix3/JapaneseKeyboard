package com.kazumaproject.custom_keyboard.feedback

import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.inputmethod.CursorAnchorInfo
import java.util.ArrayDeque

/**
 * One editor session, shared by the docked, floating and split keyboards. Only the effect
 * waits for geometry. Never retain an editor snapshot or ask for text around the selection.
 */
class CursorCharacterPop(
    private val host: View,
    private val selectionStart: () -> Int,
) {
    /** Screen coordinates, already mapped by the IME's insertion marker tracker. */
    data class Marker(val x: Float, val top: Float, val bottom: Float, val isRtl: Boolean)

    private data class Pending(
        val glyph: InputCharacterPopGlyph,
        val settings: InputCharacterPopSettings,
        val end: Int,
        val deadline: Long,
        val atKey: () -> Unit,
    ) {
        var expiresAt = deadline
    }

    private val renderer = InputCharacterPop(host).apply { enabled = true }
    internal val activeGlyphs get() = renderer.activeGlyphs
    private val handler = Handler(Looper.getMainLooper())
    private val pending = ArrayDeque<Pending>()
    private val expire = Runnable {
        expirePending()
        scheduleTimeout()
    }

    internal fun submit(glyph: InputCharacterPopGlyph, settings: InputCharacterPopSettings, atKey: () -> Unit) {
        if (!renderer.enabled) return
        expirePending()
        // Editor selection callbacks may lag behind multiple accepted keystrokes.
        val start = maxOf(selectionStart(), pending.peekLast()?.end ?: -1)
        if (start < 0 || start > Int.MAX_VALUE - glyph.text.length) {
            atKey()
            return
        }
        if (pending.size == InputCharacterPopSpec.MAX_ACTIVE) pending.removeFirst().atKey()
        pending.addLast(Pending(glyph, settings, start + glyph.text.length,
            SystemClock.uptimeMillis() + WAIT_MS, atKey))
        scheduleTimeout()
    }

    fun update(info: CursorAnchorInfo?, marker: Marker?) {
        if (pending.isEmpty() || info == null) return
        expirePending()
        val end = info.selectionEnd
        if (end >= 0 && info.selectionStart == end) {
            while (pending.isNotEmpty() && pending.first.end <= end) {
                val entry = pending.removeFirst()
                // A coalesced update may have bounds for several glyphs, but only one caret.
                val center = resolve(info, entry, marker.takeIf { entry.end == end })
                if (center == null || !show(entry, center, info)) entry.atKey()
            }
        }
        scheduleTimeout()
    }

    private fun resolve(info: CursorAnchorInfo, entry: Pending, marker: Marker?): PointF? {
        val text = entry.glyph.text
        val start = entry.end - text.length
        val composing = info.composingText
        val offset = start - info.composingTextStart
        if (composing != null && info.composingTextStart >= 0 && offset >= 0 && offset < composing.length &&
            !composing.regionMatches(offset, text, 0, text.length)) return null

        // CursorAnchorInfo indexes UTF-16 code units. An editor may supply bounds only
        // for the first unit of a surrogate pair or a combining sequence.
        val bounds = RectF()
        for (index in start until entry.end) {
            val rect = info.getCharacterBounds(index) ?: continue
            val flags = info.getCharacterBoundsFlags(index)
            if (flags and CursorAnchorInfo.FLAG_HAS_INVISIBLE_REGION != 0 &&
                flags and CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION == 0) return null
            if (rect.isEmpty || !rect.left.isFinite() || !rect.top.isFinite() ||
                !rect.right.isFinite() || !rect.bottom.isFinite()) continue
            bounds.union(rect)
        }
        if (!bounds.isEmpty) {
            val point = floatArrayOf(bounds.centerX(), bounds.centerY())
            info.matrix.mapPoints(point)
            return PointF(point[0], point[1])
        }

        // The insertion marker is on the trailing edge. Estimate half the run width
        // using the key font's proportions scaled to the editor's line height.
        if (marker == null || marker.bottom <= marker.top) return null
        val paint = entry.glyph.paint
        val width = paint.measureText(text) / paint.fontSpacing * (marker.bottom - marker.top)
        return PointF(marker.x + (if (marker.isRtl) width else -width) / 2f,
            (marker.top + marker.bottom) / 2f)
    }

    private fun show(entry: Pending, center: PointF, info: CursorAnchorInfo): Boolean {
        val root = host.rootView
        val origin = IntArray(2).also(root::getLocationOnScreen)
        val x = (center.x - origin[0]) / root.scaleX
        val y = (center.y - origin[1]) / root.scaleY
        if (!x.isFinite() || !y.isFinite() || x < 0 || y < 0 || x >= root.width || y >= root.height) return false
        renderer.settings = entry.settings
        val play = renderer.prepare {
            val mode = entry.settings.colorMode
            val editorColor = if (mode == PopColorMode.EDITOR && Build.VERSION.SDK_INT >= 34) {
                info.textAppearanceInfo?.textColor
            } else null
            val night = root.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
            val colors = CursorPopColors.resolve(mode, night, editorColor, entry.glyph.paint.color,
                entry.glyph.keyboardBackground)
            val paint = Paint(entry.glyph.paint).apply {
                shader = null
                colorFilter = null
                style = Paint.Style.FILL
                clearShadowLayer()
                color = colors.fill
            }
            val density = root.resources.displayMetrics.density
            val outline = entry.settings.outlinePaint(paint, colors.outline, density)
            entry.glyph.copy(paint = paint, outline = outline, centerX = x, centerY = y,
                outlineBlurPx = entry.settings.outlineBlurTenthsDp * density / 10f)
        } ?: return false
        play()
        return true
    }

    private fun InputCharacterPopSettings.outlinePaint(fill: Paint, tint: Int, density: Float): Paint? {
        if (outlineWidthTenthsDp == 0 || outlineOpacityPercent == 0) return null
        return Paint(fill).apply {
            color = tint
            isAntiAlias = true
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            // Half of a centered stroke is covered by the fill.
            strokeWidth = 2f * outlineWidthTenthsDp * density / 10f
            alpha = (outlineOpacityPercent * 255 + 50) / 100
        }
    }

    private fun expirePending() {
        val first = pending.peekFirst() ?: return
        val now = SystemClock.uptimeMillis()
        // A slow first layout can block both the cursor callback and its timeout on the
        // main thread. Let queued updates run on resume, once for the whole affected burst.
        if (first.expiresAt == first.deadline && now - first.deadline >= STALL_MS) {
            val until = now + RESUME_MS
            for (entry in pending) {
                if (entry.deadline >= until) break
                entry.expiresAt = minOf(until, entry.deadline - WAIT_MS + MAX_WAIT_MS)
            }
        }
        while (pending.isNotEmpty() && pending.first.expiresAt <= now) pending.removeFirst().atKey()
    }

    private fun scheduleTimeout() {
        handler.removeCallbacks(expire)
        pending.peekFirst()?.let { handler.postAtTime(expire, it.expiresAt) }
    }

    /** Subscription rejected in this editor. Already accepted keystrokes still get feedback. */
    fun unavailable() {
        while (pending.isNotEmpty()) pending.removeFirst().atKey()
        close()
    }

    fun close() {
        handler.removeCallbacks(expire)
        pending.clear()
        renderer.enabled = false
    }

    private companion object {
        const val WAIT_MS = 120L
        const val STALL_MS = 32L
        const val RESUME_MS = 48L
        const val MAX_WAIT_MS = 500L
    }
}
