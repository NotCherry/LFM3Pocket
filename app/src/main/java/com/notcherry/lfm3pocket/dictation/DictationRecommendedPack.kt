package com.notcherry.lfm3pocket.dictation

/**
 * Batch 5 (UI audit panel 6): Dictation opens with one decision, not a
 * catalog. The recommended pack is the smallest shipped pack that actually
 * transcribes the user's language offline:
 *
 * - English: tstt Accurate (~117 MB, English-only) instead of the ~671 MB
 *   multilingual pack.
 * - Polish / Spanish / German / Portuguese: Parakeet TDT v3, the only
 *   shipped pack covering those languages (25 EU languages). The tstt and
 *   Whistle packs are English-only and must never be recommended here.
 * - Unknown/future languages fall back to Parakeet v3 (widest coverage).
 *
 * Everything else (live captions, diarization, English-only packs) lives
 * under "All models" in the sheet.
 */
enum class RecommendedDictationPack {
    PARAKEET_V3,
    TSTT_ACCURATE,
}

object DictationRecommendedPack {
    fun forLanguage(languageTag: String?): RecommendedDictationPack {
        val language = languageTag
            ?.trim()
            ?.replace('_', '-')
            ?.substringBefore('-')
            ?.lowercase()
            .orEmpty()
        return if (language == "en") {
            RecommendedDictationPack.TSTT_ACCURATE
        } else {
            RecommendedDictationPack.PARAKEET_V3
        }
    }
}
