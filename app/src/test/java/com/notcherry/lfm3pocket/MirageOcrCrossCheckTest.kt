package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #583 PR4: Mirage OCR vs detail transcription cross-check (CER). */
class MirageOcrCrossCheckTest {

    @Test
    fun identicalReadersAgreeWithZeroCer() {
        val result = MirageOcrCrossCheck.compare(
            listOf("Kup mleko", "Spotkanie 12.05.2027"),
            listOf("Kup mleko", "Spotkanie 12.05.2027"),
        )
        assertEquals(CrossCheckVerdict.AGREE, result.verdict)
        assertEquals(0.0, result.cer!!, 0.0001)
        assertEquals(1.0, result.similarity!!, 0.0001)
        assertTrue(result.unmatchedOcrLines.isEmpty())
    }

    @Test
    fun caseAndWhitespaceDifferencesAreNotErrors() {
        val result = MirageOcrCrossCheck.compare(
            listOf("kup   mleko"),
            listOf("Kup mleko"),
        )
        assertEquals(CrossCheckVerdict.AGREE, result.verdict)
    }

    @Test
    fun oneCharOffIsReviewDiacriticsCount() {
        val review = MirageOcrCrossCheck.compare(listOf("Kup mleka"), listOf("Kup mleko"))
        assertEquals(CrossCheckVerdict.REVIEW, review.verdict)
        assertEquals(1.0 / 9.0, review.cer!!, 0.0001)

        // Dropping Polish diacritics is exactly what the check must catch.
        val stripped = MirageOcrCrossCheck.compare(listOf("zazolc"), listOf("zażółć"))
        assertEquals(CrossCheckVerdict.DISAGREE, stripped.verdict)
        assertEquals(4.0 / 6.0, stripped.cer!!, 0.0001)
    }

    @Test
    fun emptySidesHaveNoCer() {
        val noReference = MirageOcrCrossCheck.compare(listOf("Kup mleko"), emptyList())
        assertEquals(CrossCheckVerdict.NO_REFERENCE, noReference.verdict)
        assertNull(noReference.cer)

        val noTranscription = MirageOcrCrossCheck.compare(emptyList(), listOf("Kup mleko"))
        assertEquals(CrossCheckVerdict.NO_TRANSCRIPTION, noTranscription.verdict)
        assertEquals(listOf("Kup mleko"), noTranscription.unmatchedOcrLines)
    }

    @Test
    fun disagreeingLineGetsUncertaintyMarkOnce() {
        val annotated = MirageOcrCrossCheck.annotateUncertain(
            listOf("Kup mleko", "Spotkanie jutro", "Nieczytelne [?]"),
            listOf("Kup mleko", "Zupełnie co innego", "Nieczytelne"),
        )
        assertEquals("Kup mleko", annotated[0])
        assertEquals("Spotkanie jutro [?]", annotated[1])
        assertEquals("Nieczytelne [?]", annotated[2])
    }

    @Test
    fun droppedOcrLineIsReportedUnmatched() {
        val result = MirageOcrCrossCheck.compare(
            listOf("Kup mleko"),
            listOf("Kup mleko", "Zapłać rachunek za prąd"),
        )
        assertEquals(listOf("Zapłać rachunek za prąd"), result.unmatchedOcrLines)
    }

    @Test
    fun levenshteinAndCerBasics() {
        assertEquals(3, MirageOcrCrossCheck.levenshtein("kitten", "sitting"))
        assertEquals(0, MirageOcrCrossCheck.levenshtein("", ""))
        assertEquals(0.0, MirageOcrCrossCheck.cer("", ""), 0.0001)
        assertEquals(1.0, MirageOcrCrossCheck.cer("", "x"), 0.0001)
    }
}
