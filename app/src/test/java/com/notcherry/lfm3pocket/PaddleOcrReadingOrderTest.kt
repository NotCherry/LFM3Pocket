@file:Suppress("ReturnCount", "LongParameterList")
package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaddleOcrReadingOrderTest {
    private fun line(
        text: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        confidence: Double? = 0.95,
    ): PaddleOcrLine = PaddleOcrLine.fromBox(
        id = 1,
        text = text,
        box = MirageBox(left, top, right, bottom),
        confidence = confidence,
    )

    @Test
    fun sanitizeDropsBlankTrimsAndReassignsIds() {
        val lines = PaddleOcrLine.sanitize(
            listOf(
                PaddleOcrLine(id = 7, text = "  a  b  "),
                PaddleOcrLine(id = 9, text = "   "),
                PaddleOcrLine(id = 3, text = "zażółć"),
            ),
        )
        assertEquals(listOf("a  b", "zażółć"), lines.map { it.text })
        assertEquals(listOf(1, 2), lines.map { it.id })
    }

    @Test
    fun lowConfidenceLineIsMarkedNotCorrected() {
        val uncertain = line("może jutro", 50, 100, 450, 140, confidence = 0.42)
        assertTrue(uncertain.isLowConfidence)
        assertEquals("może jutro [?]", uncertain.displayText())
        assertEquals("może jutro", uncertain.text)
    }

    @Test
    fun twoColumnsReadDownThenAcross() {
        val ordered = PaddleOcrReadingOrder.order(
            listOf(
                line("R1", 550, 100, 950, 140),
                line("L2", 50, 160, 450, 200),
                line("R2", 550, 160, 950, 200),
                line("L1", 50, 100, 450, 140),
            ),
        )
        assertEquals(listOf("L1", "L2", "R1", "R2"), ordered.map { it.text })
        assertEquals(listOf(1, 2, 3, 4), ordered.map { it.id })
    }

    @Test
    fun spanningTitleAndFooterSeparateColumnBlock() {
        val ordered = PaddleOcrReadingOrder.order(
            listOf(
                line("R1", 550, 120, 950, 160),
                line("Footer", 50, 900, 950, 940),
                line("L1", 50, 120, 450, 160),
                line("Title", 50, 20, 950, 60),
                line("L2", 50, 180, 450, 220),
                line("R2", 550, 180, 950, 220),
            ),
        )
        assertEquals(
            listOf("Title", "L1", "L2", "R1", "R2", "Footer"),
            ordered.map { it.text },
        )
    }

    @Test
    fun singleFullWidthColumnReadsTopToBottom() {
        val ordered = PaddleOcrReadingOrder.order(
            listOf(
                line("third", 50, 220, 850, 260),
                line("first", 50, 100, 850, 140),
                line("second", 50, 160, 850, 200),
            ),
        )
        assertEquals(listOf("first", "second", "third"), ordered.map { it.text })
    }

    @Test
    fun receiptColumnsStaySeparateForRowPairing() {
        val columns = PaddleOcrReadingOrder.columns(
            listOf(
                line("Mleko", 50, 100, 600, 140),
                line("4,50", 750, 100, 950, 140),
                line("Chleb", 50, 160, 600, 200),
                line("6,00", 750, 160, 950, 200),
            ),
        )
        assertEquals(2, columns.size)
        assertEquals(listOf("Mleko", "Chleb"), columns[0].map { it.text })
        assertEquals(listOf("4,50", "6,00"), columns[1].map { it.text })
    }

    @Test
    fun unpositionedLinesKeepInputOrderAfterPositioned() {
        val ordered = PaddleOcrReadingOrder.order(
            listOf(
                PaddleOcrLine(id = 1, text = "no geometry"),
                line("positioned", 50, 100, 450, 140),
            ),
        )
        assertEquals(listOf("positioned", "no geometry"), ordered.map { it.text })
    }

    @Test
    fun mergeRowFragmentsJoinsSplitLineWithMinConfidence() {
        val merged = PaddleOcrReadingOrder.mergeRowFragments(
            listOf(
                line("Spotkanie", 50, 100, 300, 140, confidence = 0.97),
                line("jutro", 320, 100, 450, 140, confidence = 0.81),
                line("o dziewiątej", 50, 160, 450, 200, confidence = 0.93),
            ),
        )
        assertEquals(listOf("Spotkanie jutro", "o dziewiątej"), merged.map { it.text })
        assertEquals(0.81, merged[0].confidence ?: -1.0, 0.0001)
    }

    @Test
    fun mergeRowFragmentsNeverMergesAcrossColumns() {
        val merged = PaddleOcrReadingOrder.mergeRowFragments(
            listOf(
                line("L1", 50, 100, 450, 140),
                line("R1", 550, 100, 950, 140),
            ),
        )
        assertEquals(listOf("L1", "R1"), merged.map { it.text })
    }
}
