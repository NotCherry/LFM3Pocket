package com.notcherry.lfm3pocket

import java.util.regex.Pattern

/** Heuristic gate for optional English-only on-device tiny-voca TTS. */
object EnglishSpeechHeuristics {
    private val POLISH: Pattern = Pattern.compile("[ąćęłńóśźżĄĆĘŁŃÓŚŹŻ]")
    private val LATIN_LETTER: Pattern = Pattern.compile("[A-Za-z]")
    private val ASCII_DIGIT: Pattern = Pattern.compile("[0-9]")
    private val NON_ASCII_LETTER: Pattern = Pattern.compile("[\\p{L}&&[^A-Za-z]]")

    enum class LikelyLanguage { ENGLISH, NON_ENGLISH, EMPTY }

    /** Strip markdown-ish noise already removed upstream; detect obvious Polish vs Latin letters. */
    @JvmStatic
    fun classify(text: String?): LikelyLanguage {
        if (text.isNullOrBlank()) return LikelyLanguage.EMPTY
        if (POLISH.matcher(text).find()) return LikelyLanguage.NON_ENGLISH
        if (LATIN_LETTER.matcher(text).find()) return LikelyLanguage.ENGLISH
        if (ASCII_DIGIT.matcher(text).find() && !NON_ASCII_LETTER.matcher(text).find()) {
            return LikelyLanguage.ENGLISH
        }
        return LikelyLanguage.NON_ENGLISH
    }
}
