package com.kazumaproject.markdownhelperkeyboard.ime_service

import java.text.Normalizer

// One kana and any following combining or half-width voicing marks.
private val kanaWithVoicingMarks = Regex("[ぁ-ゖゝゞァ-ヺヽヾｦ-ﾝ][\u3099\u309Aﾞﾟ]*")

internal fun String.stripKanaModifiers(): String = kanaWithVoicingMarks.replace(this) { match ->
    val kana = match.value.first()
    when (kana) {
        'ぁ' -> "あ"
        'ぃ' -> "い"
        'ぅ' -> "う"
        'ぇ' -> "え"
        'ぉ' -> "お"
        'っ' -> "つ"
        'ゃ' -> "や"
        'ゅ' -> "ゆ"
        'ょ' -> "よ"
        'ァ' -> "ア"
        'ィ' -> "イ"
        'ゥ' -> "ウ"
        'ェ' -> "エ"
        'ォ' -> "オ"
        'ッ' -> "ツ"
        'ャ' -> "ヤ"
        'ュ' -> "ユ"
        'ョ' -> "ヨ"
        'ｧ' -> "ｱ"
        'ｨ' -> "ｲ"
        'ｩ' -> "ｳ"
        'ｪ' -> "ｴ"
        'ｫ' -> "ｵ"
        'ｯ' -> "ﾂ"
        'ｬ' -> "ﾔ"
        'ｭ' -> "ﾕ"
        'ｮ' -> "ﾖ"
        'ゔ', 'ヴ' -> kana.toString()
        'う', 'ウ', 'ｳ' -> when (match.value.getOrNull(1)) {
            // Preserve the original spelling of decomposed ゔ, ヴ, and half-width ｳﾞ.
            '\u3099', 'ﾞ' -> match.value.take(2)
            else -> kana.toString()
        }
        // A precomposed voiced kana decomposes into its base kana followed by the mark.
        else -> Normalizer.normalize(kana.toString(), Normalizer.Form.NFD).first().toString()
    }
}
