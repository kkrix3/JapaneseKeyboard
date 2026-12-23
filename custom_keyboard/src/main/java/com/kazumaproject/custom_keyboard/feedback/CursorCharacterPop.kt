package com.kazumaproject.custom_keyboard.feedback

import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.inputmethod.CursorAnchorInfo
import java.util.ArrayDeque
import kotlin.math.abs

/**
 * One editor session, shared by the docked, floating and split keyboards. Only the effect
 * waits for geometry. Never retain an editor snapshot or ask for text around the selection.
 */
class CursorCharacterPop(
    private val host: View,
    private val liveRevision: () -> Long? = { null },
    private val liveComposition: (Long) -> LiveComposition? = { null },
    private val selectionStart: () -> Int,
) {
    /** Screen coordinates, already mapped by the IME's insertion marker tracker. */
    data class Marker(val x: Float, val top: Float, val bottom: Float, val isRtl: Boolean)

    /** Consulted only while handling a notification. Never stored with the animation. */
    class LiveComposition(
        val start: Int?,
        val text: String,
        val caretOffset: Int,
        val converted: Boolean,
    )

    private data class Pending(
        val glyph: InputCharacterPopGlyph,
        val settings: InputCharacterPopSettings,
        val end: Int,
        val revision: Long?,
        val submittedAt: Long,
        val atKey: () -> Unit,
    ) {
        val deadline = submittedAt + if (revision == null) WAIT_MS else LIVE_WAIT_MS
        var expiresAt = deadline
    }

    private val renderer = InputCharacterPop(host).apply { enabled = true }
    internal val activeGlyphs get() = renderer.activeGlyphs
    // Session-local duration only. Lets device tests distinguish a real timeout
    // from rejecting an available position or losing the subscription.
    internal var lastTimeoutMs: Long? = null
        private set
    private val handler = Handler(Looper.getMainLooper())
    private val pending = ArrayDeque<Pending>()
    private val expire = Runnable {
        expirePending()
        scheduleTimeout()
    }

    internal fun submit(glyph: InputCharacterPopGlyph, settings: InputCharacterPopSettings, atKey: () -> Unit) {
        if (!renderer.enabled) return
        expirePending()
        val revision = liveRevision()
        // A new non-live edit cannot supply geometry for an outstanding live conversion.
        if (revision == null && pending.peekLast()?.revision != null) {
            while (pending.isNotEmpty()) pending.removeFirst().atKey()
        }
        // Editor selection callbacks may lag behind multiple accepted keystrokes.
        val start = maxOf(selectionStart(), pending.peekLast()?.end ?: -1)
        if ((start < 0 && revision == null) || start > Int.MAX_VALUE - glyph.text.length) {
            atKey()
            return
        }
        // A live editor may first report the composing range with its candidate.
        val expectedEnd = if (start < 0) -1 else start + glyph.text.length
        if (pending.size == InputCharacterPopSpec.MAX_ACTIVE) pending.removeFirst().atKey()
        pending.addLast(Pending(glyph, settings, expectedEnd, revision,
            SystemClock.uptimeMillis(), atKey))
        scheduleTimeout()
    }

    fun update(info: CursorAnchorInfo?, marker: Marker?) {
        if (pending.isEmpty() || info == null) return
        expirePending()
        val end = info.selectionEnd
        if (end >= 0 && info.selectionStart == end) {
            val revision = pending.peekLast()?.revision
            if (revision != null) {
                liveComposition(revision)?.let { updateLive(info, marker, it) }
            } else {
                while (pending.isNotEmpty() && pending.first.end <= end) {
                    val entry = pending.removeFirst()
                    // A coalesced update may have bounds for several glyphs, but only one caret.
                    val anchor = resolve(info, entry, marker.takeIf { entry.end == end })
                    if (anchor == null || !show(entry, anchor, info)) entry.atKey()
                }
            }
        }
        scheduleTimeout()
    }

    private fun updateLive(info: CursorAnchorInfo, marker: Marker?, write: LiveComposition) {
        val end = info.selectionEnd
        val offset = write.caretOffset
        if (offset !in 1..write.text.length || end < offset) return
        val start = end - offset
        // An earlier candidate or transient flick preview can arrive after this keystroke.
        // Leave it pending until the editor acknowledges the current write.
        if (write.start != null && write.start != start) return
        if (info.composingTextStart >= 0 && info.composingTextStart != start) return
        if (info.composingText?.let { !write.text.contentEquals(it) } == true) return
        if (write.start == null && info.composingTextStart < 0 && end != pending.last.end) return

        // Only the most recent accepted action owns the insertion marker. Earlier raw
        // letters may still have individual bounds, but conversion breaks that mapping.
        while (pending.size > 1) {
            val earlier = pending.removeFirst()
            val point = if (!write.converted && earlier.end < end &&
                earlier.end - earlier.glyph.text.length >= start && info.composingText != null
            ) resolve(info, earlier, null) else null
            if (point == null || !show(earlier, point, info)) earlier.atKey()
        }
        val entry = pending.removeFirst()
        // The final displayed character supplies geometry, never the glyph to draw.
        val raw = entry.glyph.text
        val length = if (!write.converted && write.text.regionMatches(offset - raw.length, raw, 0, raw.length)) {
            raw.length
        } else {
            Character.charCount(Character.codePointBefore(write.text, offset))
        }
        val point = resolveGeometry(info, entry, marker, end - length, end)
        if (point == null || !show(entry, point, info)) entry.atKey()
    }

    private fun resolve(info: CursorAnchorInfo, entry: Pending, marker: Marker?): PointF? {
        val text = entry.glyph.text
        val start = entry.end - text.length
        val composing = info.composingText
        val offset = start - info.composingTextStart
        if (composing != null && info.composingTextStart >= 0 && offset >= 0 && offset < composing.length &&
            !composing.regionMatches(offset, text, 0, text.length)) return null
        return resolveGeometry(info, entry, marker, start, entry.end)
    }

    private fun resolveGeometry(
        info: CursorAnchorInfo, entry: Pending, marker: Marker?, start: Int, end: Int,
    ): PointF? {
        val text = entry.glyph.text
        // CursorAnchorInfo indexes UTF-16 code units. An editor may supply bounds only
        // for the first unit of a surrogate pair or a combining sequence.
        val bounds = RectF()
        for (index in start until end) {
            val rect = info.getCharacterBounds(index) ?: continue
            val flags = info.getCharacterBoundsFlags(index)
            if (flags and CursorAnchorInfo.FLAG_HAS_INVISIBLE_REGION != 0 &&
                flags and CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION == 0) return null
            if (rect.isEmpty || !rect.left.isFinite() || !rect.top.isFinite() ||
                !rect.right.isFinite() || !rect.bottom.isFinite()) continue
            bounds.union(rect)
        }
        if (entry.settings.cursorRight) {
            // Prefer the actual caret after a line wrap. Earlier entries in a batched
            // update can only use their own mapped character bounds.
            if (marker != null && marker.x.isFinite() && marker.top.isFinite() &&
                marker.bottom.isFinite() && marker.bottom > marker.top) {
                return PointF(marker.x, (marker.top + marker.bottom) / 2f)
            }
            if (bounds.isEmpty) return null
            info.matrix.mapRect(bounds)
            return PointF(bounds.right, bounds.centerY())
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

    private fun show(entry: Pending, anchor: PointF, info: CursorAnchorInfo): Boolean {
        val root = host.rootView
        val origin = IntArray(2).also(root::getLocationOnScreen)
        if (root.scaleX <= 0f || root.scaleY <= 0f || root.width <= 0 || root.height <= 0) return false
        anchor.x = (anchor.x - origin[0]) / root.scaleX
        anchor.y = (anchor.y - origin[1]) / root.scaleY
        if (!anchor.x.isFinite() || !anchor.y.isFinite() || anchor.x < 0 || anchor.y < 0 ||
            anchor.x > root.width || anchor.y >= root.height) return false
        if (entry.settings.cursorRight) placeBesideCaret(entry, anchor, root)
        else if (anchor.x >= root.width) return false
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
            entry.glyph.copy(paint = paint, outline = outline, centerX = anchor.x, centerY = anchor.y,
                outlineBlurPx = entry.settings.outlineBlurTenthsDp * density / 10f)
        } ?: return false
        play()
        return true
    }

    /** Keep the center fixed throughout the animation, including shrinking animations. */
    private fun placeBesideCaret(entry: Pending, point: PointF, root: View) {
        val glyph = entry.glyph
        val settings = entry.settings
        val density = root.resources.displayMetrics.density
        val gap = settings.cursorGapDp * density / root.scaleX
        val ink = Rect()
        glyph.paint.getTextBounds(glyph.text, 0, glyph.text.length, ink)
        val scale = maxOf(settings.startScalePercent, settings.endScalePercent) / 100f
        val rim = if (settings.outlineWidthTenthsDp > 0 && settings.outlineOpacityPercent > 0) {
            (settings.outlineWidthTenthsDp + settings.outlineBlurTenthsDp * scale) * density / 10f
        } else 0f
        val halfWidth = (ink.width() * scale / 2f + rim) * abs(glyph.scaleX)
        val halfHeight = (ink.height() * scale / 2f + rim) * abs(glyph.scaleY)
        point.x = sideCenter(point.x, root.width.toFloat(), halfWidth, gap)
        val margin = minOf(halfHeight, root.height / 2f)
        point.y = point.y.coerceIn(margin, root.height - margin)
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
                entry.expiresAt = minOf(until, entry.submittedAt + MAX_WAIT_MS)
            }
        }
        while (pending.isNotEmpty() && pending.first.expiresAt <= now) {
            val entry = pending.first
            // The live search and the editor's next layout are separate waits. Only
            // a confirmed write for the latest action can use the extra layout budget.
            // Anchor it to the original deadline so repeated notifications cannot renew it.
            val layoutDeadline = entry.deadline + WAIT_MS
            if (entry === pending.last && entry.revision != null && now < layoutDeadline &&
                liveComposition(entry.revision) != null) {
                entry.expiresAt = layoutDeadline
                break
            }
            lastTimeoutMs = now - entry.submittedAt
            pending.removeFirst().atKey()
        }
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

    internal companion object {
        // Keep the glyph on the physical right (even in RTL) if it fits. Reduce
        // the gap before switching sides. Never move an invalid anchor on-screen.
        fun sideCenter(caret: Float, width: Float, radius: Float, gap: Float): Float {
            return when {
                width - caret >= 2 * radius -> minOf(caret + gap + radius, width - radius)
                caret >= 2 * radius -> maxOf(caret - gap - radius, radius)
                width < 2 * radius -> width / 2f
                caret <= width / 2f -> width - radius
                else -> radius
            }
        }

        private const val WAIT_MS = 120L
        // Live input can defer the first editor write until candidate search completes.
        private const val LIVE_WAIT_MS = 300L
        private const val STALL_MS = 32L
        private const val RESUME_MS = 48L
        private const val MAX_WAIT_MS = 500L
    }
}
