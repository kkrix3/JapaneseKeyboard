package com.kazumaproject.markdownhelperkeyboard.ime_service

import org.junit.Assert.assertEquals
import org.junit.Test

class StripKanaModifiersTest {
    @Test
    fun removesVoicingAcrossTheEntireReading() {
        assertEquals("かくせい", "がぐせい".stripKanaModifiers())
        assertEquals("はひふへほ・ゔ", "ばぴぶぺぽ・ゔ".stripKanaModifiers())
    }

    @Test
    fun expandsOnlyTheSelectedSmallKana() {
        assertEquals("かつこう", "がっこう".stripKanaModifiers())
        assertEquals("しゆやく", "しゅゃく".stripKanaModifiers())
        assertEquals("きやつつふあしよ", "ぎゃづっぷぁじょ".stripKanaModifiers())
        assertEquals("つあいうえおやゆよゎ", "っぁぃぅぇぉゃゅょゎ".stripKanaModifiers())
        assertEquals("ツアイウエオヤユヨヮ", "ッァィゥェォャュョヮ".stripKanaModifiers())
        assertEquals("ﾂｱｲｳｴｵﾔﾕﾖ", "ｯｧｨｩｪｫｬｭｮ".stripKanaModifiers())
        assertEquals("ゕゖ・ヵヶ・三ヶ所", "ゕゖ・ヵヶ・三ヶ所".stripKanaModifiers())
    }

    @Test
    fun preservesVuInItsOriginalEncodingEvenWhenNeighboringKanaChange() {
        assertEquals("ゔあ", "ゔぁ".stripKanaModifiers())
        val vu = "ゔヴう\u3099ウ\u3099ｳﾞ"
        assertEquals("か${vu}つ", "が${vu}っ".stripKanaModifiers())
    }

    @Test
    fun preservesScriptAndWidthIncludingForDecomposedKana() {
        assertEquals("ふ・ハヒヨ・ﾌﾋﾖ", "ふ\u309A・ハ\u3099ピョ・ﾌﾞﾋﾟｮ".stripKanaModifiers())
        assertEquals("ヴワ", "ヴヷ".stripKanaModifiers())
    }

    @Test
    fun leavesUnrelatedTextAndStandaloneMarksUntouched() {
        val text = "A\u3099 e\u0301 é 漢字👩‍💻 ゛ ﾞ"
        assertEquals(text, text.stripKanaModifiers())
        assertEquals("", "".stripKanaModifiers())
    }
}
