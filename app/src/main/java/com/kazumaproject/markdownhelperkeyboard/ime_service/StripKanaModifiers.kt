package com.kazumaproject.markdownhelperkeyboard.ime_service

import java.text.Normalizer

// One kana and any following combining or half-width voicing marks.
private val kanaWithVoicingMarks = Regex("[ぁ-ゖゝゞァ-ヺヽヾｦ-ﾝ][\u3099\u309Aﾞﾟ]*")

internal fun String.stripKanaModifiers(): String = kanaWithVoicingMarks.replace(this) { match ->
    val kana = match.value.first()
    when (kana) {
        'ゃ' -> "や"
        'ゅ' -> "ゆ"
        'ょ' -> "よ"
        'ャ' -> "ヤ"
        'ュ' -> "ユ"
        'ョ' -> "ヨ"
        'ｬ' -> "ﾔ"
        'ｭ' -> "ﾕ"
        'ｮ' -> "ﾖ"
        // A precomposed voiced kana decomposes into its base kana followed by the mark.
        else -> Normalizer.normalize(kana.toString(), Normalizer.Form.NFD).first().toString()
    }
}
