package com.kazumaproject.custom_keyboard.feedback

import android.graphics.Color

/** Resolved once for each accepted cursor glyph. The IME never samples the editor surface. */
internal data class CursorPopColors(val fill: Int, val outline: Int) {
    companion object {
        // A heuristic for distinguishing the two theme colors, not the editor's actual contrast.
        private const val MIN_CONTRAST = 3f

        private fun opposite(color: Int): Int =
            if (Color.luminance(color) > .179f) Color.BLACK else Color.WHITE

        private fun system(night: Boolean) =
            if (night) CursorPopColors(Color.WHITE, Color.BLACK) else CursorPopColors(Color.BLACK, Color.WHITE)

        fun resolve(
            mode: PopColorMode,
            night: Boolean,
            editor: Int?,
            keyText: Int,
            keyboardBackground: Int?,
        ): CursorPopColors {
            if (mode == PopColorMode.SYSTEM) return system(night)
            if (mode == PopColorMode.EDITOR && editor != null && Color.alpha(editor) > 0) {
                return CursorPopColors(editor, opposite(editor))
            }

            // Glass and translucent key surfaces contribute RGB only. Animation opacity is separate.
            val text = keyText or Color.BLACK
            val background = keyboardBackground?.or(Color.BLACK) ?: opposite(text)
            val textLuma = Color.luminance(text)
            val backgroundLuma = Color.luminance(background)
            val contrast = (maxOf(textLuma, backgroundLuma) + .05f) /
                (minOf(textLuma, backgroundLuma) + .05f)
            val automatic = mode == PopColorMode.AUTO || mode == PopColorMode.EDITOR
            if (automatic && (keyboardBackground == null || contrast < MIN_CONTRAST)) return system(night)

            val invert = if (automatic) (textLuma > backgroundLuma) != night else mode == PopColorMode.INVERTED
            val fill = if (invert) background else text
            val other = if (invert) text else background
            return CursorPopColors(fill, if (contrast < MIN_CONTRAST) opposite(fill) else other)
        }
    }
}
