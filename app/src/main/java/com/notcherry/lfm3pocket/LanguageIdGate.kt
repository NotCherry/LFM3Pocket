package com.notcherry.lfm3pocket

import java.util.Locale

/**
 * Tiny on-device language identification gate for Hanami's supported languages
 * (en/pl/es/pt/de/hi). Pure Kotlin, no dependencies, no model file: stopword
 * scoring plus script/diacritic signals, well under 50 KB of code and data.
 *
 * Purpose: TTS voice selection and reply-language checks must not send Spanish,
 * Portuguese, or German text to an English voice just because it lacks Polish
 * diacritics. Short or ambiguous text returns [Result.Inconclusive] so callers
 * keep their previous fallback instead of guessing — a wrong confident answer
 * is worse than none.
 */
internal object LanguageIdGate {
    sealed interface Result {
        data class Detected(val locale: Locale, val confidence: Double) : Result
        data object Inconclusive : Result
    }

    private val STOPWORDS: Map<String, Set<String>> = mapOf(
        "en" to setOf(
            "the", "and", "is", "are", "you", "that", "this", "with", "for", "not",
            "have", "will", "your", "from", "they", "what", "when", "there", "can", "all",
        ),
        "pl" to setOf(
            "i", "nie", "się", "to", "na", "jest", "jak", "ale", "czy", "tak",
            "dla", "przez", "które", "może", "bardzo", "tylko", "już", "też", "być", "tego",
        ),
        "es" to setOf(
            "el", "la", "los", "las", "una", "uno", "que", "con", "por", "para",
            "esto", "está", "como", "pero", "más", "muy", "también", "puede", "quiero", "gracias",
        ),
        "pt" to setOf(
            "o", "a", "os", "as", "um", "uma", "que", "com", "por", "para",
            "isso", "está", "como", "mas", "mais", "muito", "também", "pode", "quero", "obrigado",
        ),
        "de" to setOf(
            "der", "die", "das", "und", "ist", "nicht", "ich", "mit", "für", "auf",
            "ein", "eine", "auch", "aber", "wie", "kann", "wird", "haben", "danke", "bitte",
        ),
    )

    // Distinctive letters per language; shared letters (á, é, ó) are weak signals.
    private val DIACRITICS: Map<String, String> = mapOf(
        "pl" to "ąćęłńśźż",
        "es" to "ñ¡¿",
        "pt" to "ãõç",
        "de" to "äöüß",
    )

    private const val MIN_SCORE = 4
    private const val MIN_MARGIN = 2
    private const val MIN_TOKENS = 3

    @JvmStatic
    fun detect(text: String?): Result = when {
        text.isNullOrBlank() -> Result.Inconclusive
        text.any { it in 'ऀ'..'ॿ' } -> Result.Detected(Locale("hi"), 1.0)
        else -> detectLatin(text.lowercase(Locale.ROOT))
    }

    private fun detectLatin(lower: String): Result {
        val tokens = lower.split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        return if (tokens.size < MIN_TOKENS) shortTextResult(lower) else scoredResult(lower, tokens)
    }

    private fun shortTextResult(lower: String): Result =
        // Preserve the historical strong signal: Polish diacritics alone.
        if (lower.any { it in DIACRITICS.getValue("pl") }) {
            Result.Detected(Locale("pl"), 0.9)
        } else {
            Result.Inconclusive
        }

    private fun scoredResult(lower: String, tokens: List<String>): Result {
        val ranked = score(lower, tokens).entries.sortedByDescending { it.value }
        val top = ranked.firstOrNull()
        val second = ranked.getOrNull(1)?.value ?: 0
        return if (top == null || top.value < MIN_SCORE || top.value - second < MIN_MARGIN) {
            Result.Inconclusive
        } else {
            Result.Detected(localeFor(top.key), top.value.toDouble() / (top.value + second + 2))
        }
    }

    private fun score(lower: String, tokens: List<String>): Map<String, Int> {
        val scores = HashMap<String, Int>()
        for ((lang, words) in STOPWORDS) {
            scores[lang] = tokens.count { it in words } * 2
        }
        for ((lang, letters) in DIACRITICS) {
            val hits = lower.count { it in letters }
            if (hits > 0) scores[lang] = (scores[lang] ?: 0) + minOf(hits, 3) * 2
        }
        return scores
    }

    private fun localeFor(lang: String): Locale = when (lang) {
        "en" -> Locale.US
        "pt" -> Locale("pt", "BR")
        else -> Locale(lang)
    }
}
