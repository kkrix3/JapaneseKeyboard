package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.view.View
import android.view.ViewTreeObserver
import androidx.core.view.doOnAttach
import androidx.emoji2.text.EmojiCompat

/** EmojiCompatInitializer waits for an Activity resume, which an IME-only process never receives. */
internal fun View.loadEmojiMetadataAfterDraw() {
    if (!EmojiCompat.isConfigured()) return
    val emoji = EmojiCompat.get()
    if (emoji.loadState != EmojiCompat.LOAD_STATE_DEFAULT) return

    // onWindowShown can precede attachment. Older platforms do not migrate OnDrawListeners.
    doOnAttach {
        viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
            private var posted = false

            override fun onDraw() {
                if (posted) return
                posted = true
                // Finish this traversal before starting the default loader's background executor.
                post {
                    viewTreeObserver.removeOnDrawListener(this)
                    // Startup configures MANUAL loading. Settings may have started it since onWindowShown.
                    if (emoji.loadState == EmojiCompat.LOAD_STATE_DEFAULT) emoji.load()
                }
            }
        })
    }
}
