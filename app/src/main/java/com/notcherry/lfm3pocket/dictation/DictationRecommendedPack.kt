package com.notcherry.lfm3pocket.dictation

import java.util.Locale

/**
 * Installation- and language-aware recommendation for Dictation Studio.
 *
 * - If the user already has a pack covering their language (including Nemotron 3.5 Streaming),
 *   keep that pack active instead of nagging them to download another ~671 MB pack.
 * - Otherwise recommend the smallest shipped pack that transcribes their language offline:
 *   English -> tstt Accurate (~117 MB); Polish/EU/other -> Parakeet TDT v3 (~671 MB).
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
            ?.lowercase(Locale.ROOT)
            .orEmpty()
        return if (language == "en") {
            RecommendedDictationPack.TSTT_ACCURATE
        } else {
            RecommendedDictationPack.PARAKEET_V3
        }
    }

    /** Returns null when an already-installed pack (e.g. Nemotron) already covers [languageTag]. */
    fun neededDownloadFor(languageTag: String?, status: DictationAsrStatus): RecommendedDictationPack? {
        if (ModelPackRegistry.installedCoveringLanguage(languageTag, status) != null) {
            return null
        }
        return forLanguage(languageTag)
    }
}
