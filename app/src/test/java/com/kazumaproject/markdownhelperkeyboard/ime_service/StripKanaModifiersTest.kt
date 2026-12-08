package com.kazumaproject.markdownhelperkeyboard.ime_service

import org.junit.Assert.assertEquals
import org.junit.Test

class StripKanaModifiersTest {
    @Test
    fun removesVoicingAcrossTheEntireReading() {
        assertEquals("かくせい", "がぐせい".stripKanaModifiers())
        assertEquals("はひふへほ・う", "ばぴぶぺぽ・ゔ".stripKanaModifiers())
    }

    @Test
    fun expandsSmallYaYuYoAndPreservesOtherSmallKana() {
        assertEquals("しゆやく", "しゅゃく".stripKanaModifiers())
        assertEquals("きやつっふぁしよ", "ぎゃづっぷぁじょ".stripKanaModifiers())
    }

    @Test
    fun preservesScriptAndWidthIncludingForDecomposedKana() {
        assertEquals("ふ・ハヒヨ・ﾌﾋﾖ", "ふ\u309A・ハ\u3099ピョ・ﾌﾞﾋﾟｮ".stripKanaModifiers())
        assertEquals("ウワ", "ヴヷ".stripKanaModifiers())
    }

    @Test
    fun leavesUnrelatedTextAndStandaloneMarksUntouched() {
        val text = "A\u3099 e\u0301 é 漢字👩‍💻 ゛ ﾞ"
        assertEquals(text, text.stripKanaModifiers())
        assertEquals("", "".stripKanaModifiers())
    }
}
