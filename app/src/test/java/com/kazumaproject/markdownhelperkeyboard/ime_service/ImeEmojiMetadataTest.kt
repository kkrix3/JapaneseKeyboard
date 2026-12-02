package com.kazumaproject.markdownhelperkeyboard.ime_service

import android.view.View
import android.view.ViewTreeObserver
import androidx.emoji2.text.EmojiCompat
import org.junit.Test
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class ImeEmojiMetadataTest {
    private val view = mock<View>()
    private val observer = mock<ViewTreeObserver>()
    private val emoji = mock<EmojiCompat>()

    private fun configured(test: () -> Unit) {
        mockStatic(EmojiCompat::class.java).use { singleton ->
            singleton.`when`<Boolean> { EmojiCompat.isConfigured() }.thenReturn(true)
            singleton.`when`<EmojiCompat> { EmojiCompat.get() }.thenReturn(emoji)
            whenever(view.isAttachedToWindow).thenReturn(true)
            whenever(view.viewTreeObserver).thenReturn(observer)
            test()
        }
    }

    private fun drawTwice(): Runnable {
        val listener = argumentCaptor<ViewTreeObserver.OnDrawListener>()
        verify(observer).addOnDrawListener(listener.capture())
        listener.firstValue.onDraw()
        listener.firstValue.onDraw()
        val task = argumentCaptor<Runnable>()
        verify(view, times(1)).post(task.capture())
        verify(emoji, never()).load()
        return task.firstValue
    }

    @Test fun requestIsPostedOnlyAfterDrawing() = configured {
        whenever(emoji.loadState).thenReturn(EmojiCompat.LOAD_STATE_DEFAULT)
        view.loadEmojiMetadataAfterDraw()
        verify(view, never()).post(any())
        drawTwice().run()
        verify(observer).removeOnDrawListener(any())
        verify(emoji).load()
    }

    @Test fun windowShownBeforeAttachRegistersOnTheAttachedObserver() = configured {
        whenever(emoji.loadState).thenReturn(EmojiCompat.LOAD_STATE_DEFAULT)
        whenever(view.isAttachedToWindow).thenReturn(false)
        view.loadEmojiMetadataAfterDraw()
        verify(observer, never()).addOnDrawListener(any())
        val attach = argumentCaptor<View.OnAttachStateChangeListener>()
        verify(view).addOnAttachStateChangeListener(attach.capture())
        attach.firstValue.onViewAttachedToWindow(view)
        drawTwice().run()
        verify(emoji).load()
    }

    @Test fun settingsCanStartLoadingBetweenDrawAndPostedTask() = configured {
        whenever(emoji.loadState).thenReturn(EmojiCompat.LOAD_STATE_DEFAULT)
        view.loadEmojiMetadataAfterDraw()
        val task = drawTwice()
        whenever(emoji.loadState).thenReturn(EmojiCompat.LOAD_STATE_LOADING)
        task.run()
        verify(emoji, never()).load()
    }

    @Test fun redisplaySkipsInFlightSuccessfulAndFailedLoads() = configured {
        for (state in listOf(EmojiCompat.LOAD_STATE_LOADING, EmojiCompat.LOAD_STATE_SUCCEEDED, EmojiCompat.LOAD_STATE_FAILED)) {
            whenever(emoji.loadState).thenReturn(state)
            view.loadEmojiMetadataAfterDraw()
        }
        verify(observer, never()).addOnDrawListener(any())
        verify(emoji, never()).load()
    }

    @Test fun unconfiguredProcessSkipsSingletonAccess() {
        mockStatic(EmojiCompat::class.java).use { singleton ->
            singleton.`when`<Boolean> { EmojiCompat.isConfigured() }.thenReturn(false)
            view.loadEmojiMetadataAfterDraw()
            singleton.verify({ EmojiCompat.get() }, never())
            verify(view, never()).viewTreeObserver
        }
    }
}
