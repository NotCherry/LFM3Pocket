package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.dictation.DictationRecommendedPack
import com.notcherry.lfm3pocket.dictation.RecommendedDictationPack
import org.junit.Assert.assertEquals
import org.junit.Test

/** Batch 5: one recommended voice pack per user language, never English-only. */
class DictationRecommendedPackTest {
    @Test
    fun englishGetsTheSmallerEnglishPack() {
        assertEquals(
            RecommendedDictationPack.TSTT_ACCURATE,
            DictationRecommendedPack.forLanguage("en"),
        )
        assertEquals(
            RecommendedDictationPack.TSTT_ACCURATE,
            DictationRecommendedPack.forLanguage("en-US"),
        )
    }

    @Test
    fun shippedNonEnglishLanguagesGetParakeet() {
        for (tag in listOf("pl", "pl-PL", "es", "de", "pt-BR", "pt_BR")) {
            assertEquals(
                tag,
                RecommendedDictationPack.PARAKEET_V3,
                DictationRecommendedPack.forLanguage(tag),
            )
        }
    }

    @Test
    fun unknownOrMissingLanguageFallsBackToWidestCoverage() {
        assertEquals(
            RecommendedDictationPack.PARAKEET_V3,
            DictationRecommendedPack.forLanguage(null),
        )
        assertEquals(
            RecommendedDictationPack.PARAKEET_V3,
            DictationRecommendedPack.forLanguage(""),
        )
        assertEquals(
            RecommendedDictationPack.PARAKEET_V3,
            DictationRecommendedPack.forLanguage("hi"),
        )
    }
}
