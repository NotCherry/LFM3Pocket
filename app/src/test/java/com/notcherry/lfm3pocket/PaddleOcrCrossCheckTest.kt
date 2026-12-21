package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaddleOcrCrossCheckTest {
    private fun paddle(text: String, confidence: Double? = 0.95): PaddleOcrLine =
        PaddleOcrLine(id = 1, text = text, confidence = confidence)

    private fun mirage(text: String): MirageTextLine =
        MirageTextLine(id = 1, text = text, score = 0.8)

    @Test
    fun caseAndPunctuationDifferencesAgree() {
        val check = PaddleOcrCrossCheck.compare(
            listOf(paddle("Spotkanie jutro, o 9:00.")),
            listOf(mirage("spotkanie jutro o 9 00")),
        )
        assertEquals(1, check.agreeCount)
        assertTrue(check.highConfidence)
        assertFalse(check.needsReview)
    }

    @Test
    fun digitDifferenceIsDisagreementDespiteHighSimilarity() {
        val check = PaddleOcrCrossCheck.compare(
            listOf(paddle("Razem 12,50 zł")),
            listOf(mirage("Razem 12,80 zł")),
        )
        assertEquals(1, check.disagreeCount)
        assertTrue(check.needsReview)
        assertFalse(check.highConfidence)
    }

    @Test
    fun strippedDiacriticsAreDisagreement() {
        // One lost diacritic in a long line: similarity stays high, but the
        // diacritic-only rule still flags it.
        val check = PaddleOcrCrossCheck.compare(
            listOf(paddle("Spotkanie w Łodzi jutro rano")),
            listOf(mirage("Spotkanie w Lodzi jutro rano")),
        )
        assertEquals(1, check.disagreeCount)
        // A diacritic-dense line read without any diacritics is so different
        // it does not even pair; it still needs review, never agreement.
        val dense = PaddleOcrCrossCheck.compare(
            listOf(paddle("Zażółć gęślą jaźń")),
            listOf(mirage("Zazolc gesla jazn")),
        )
        assertEquals(0, dense.agreeCount)
        assertTrue(dense.needsReview)
    }

    @Test
    fun unpairedLinesAreReportedOnBothSides() {
        val check = PaddleOcrCrossCheck.compare(
            listOf(paddle("tylko paddle"), paddle("wspólna linia")),
            listOf(mirage("wspólna linia"), mirage("tylko mirage")),
        )
        assertEquals(1, check.agreeCount)
        assertEquals(1, check.paddleOnlyCount)
        assertEquals(1, check.mirageOnlyCount)
        assertEquals(
            listOf(
                OcrAgreement.PADDLE_ONLY,
                OcrAgreement.AGREE,
                OcrAgreement.MIRAGE_ONLY,
            ),
            check.diffs.map { it.agreement },
        )
    }

    @Test
    fun lowConfidenceAgreementStillNeedsReview() {
        val check = PaddleOcrCrossCheck.compare(
            listOf(paddle("niepewna linia", confidence = 0.40)),
            listOf(mirage("niepewna linia")),
        )
        assertEquals(1, check.agreeCount)
        assertTrue(check.diffs[0].lowConfidence)
        assertTrue(check.needsReview)
        assertFalse(check.highConfidence)
    }

    @Test
    fun charErrorRateScoresRawText() {
        assertEquals(0.0, PaddleOcrCrossCheck.charErrorRate("abc", "abc"), 0.0001)
        assertEquals(1.0 / 3.0, PaddleOcrCrossCheck.charErrorRate("abc", "axc"), 0.0001)
        assertEquals(0.0, PaddleOcrCrossCheck.charErrorRate("", ""), 0.0001)
        assertEquals(1.0, PaddleOcrCrossCheck.charErrorRate("", "x"), 0.0001)
        // Diacritics count: one wrong character in a five-character word.
        assertEquals(0.2, PaddleOcrCrossCheck.charErrorRate("żaba!", "zaba!"), 0.0001)
    }

    @Test
    fun normalizePreservesDiacritics() {
        assertEquals("zażółć gęślą", PaddleOcrCrossCheck.normalize("  Zażółć,  gęślą! "))
        assertEquals("1250", PaddleOcrCrossCheck.digitsOf("12,50 zł"))
    }
}
