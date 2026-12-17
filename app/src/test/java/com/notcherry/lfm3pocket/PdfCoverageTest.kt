package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.Deflater

/** PDF coverage: pages read vs scan pages skipped, never silent. */
class PdfCoverageTest {
    private fun pdf(objects: List<String>): ByteArray =
        ("%PDF-1.4\n" + objects.joinToString("\n") + "\n%%EOF")
            .toByteArray(StandardCharsets.ISO_8859_1)

    private fun textStream(id: Int, text: String): String =
        "$id 0 obj\n<< /Length 64 >>\nstream\nBT ($text) Tj ET\nendstream\nendobj"

    private fun flateStream(id: Int, text: String): String {
        val input = "BT ($text) Tj ET".toByteArray(StandardCharsets.ISO_8859_1)
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(256)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            out.write(buf, 0, n)
        }
        deflater.end()
        val compressed = String(out.toByteArray(), StandardCharsets.ISO_8859_1)
        return "$id 0 obj\n<< /Filter /FlateDecode /Length ${out.size()} >>\n" +
            "stream\n$compressed\nendstream\nendobj"
    }

    @Test
    fun scanPageIsReportedSkippedInPageOrder() {
        // Objects deliberately out of page order; Kids order decides.
        val data = pdf(
            listOf(
                "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj",
                "2 0 obj\n<< /Type /Pages /Kids [5 0 R 6 0 R 7 0 R] /Count 3 >>\nendobj",
                textStream(10, "First page text"),
                "11 0 obj\n<< /Subtype /Image /Filter /DCTDecode /Length 4 >>\n" +
                    "stream\nxxxx\nendstream\nendobj",
                flateStream(12, "Third page text"),
                "5 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 10 0 R >>\nendobj",
                "6 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 11 0 R >>\nendobj",
                "7 0 obj\n<< /Type /Page /Parent 2 0 R /Contents [12 0 R] >>\nendobj",
            ),
        )
        val coverage = PdfCoverageAnalyzer.analyze(data)
        assertTrue(coverage.known)
        assertEquals(3, coverage.totalPages)
        assertEquals(listOf(1, 3), coverage.pagesWithText)
        assertEquals(listOf(2), coverage.skippedPages)
        assertTrue(coverage.promptLine().contains("skipped page(s) 2"))
    }

    @Test
    fun allTextPagesReportFullCoverage() {
        val data = pdf(
            listOf(
                "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj",
                "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj",
                "3 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 4 0 R >>\nendobj",
                textStream(4, "Only page"),
            ),
        )
        val coverage = PdfCoverageAnalyzer.analyze(data)
        assertEquals(1, coverage.readPages)
        assertTrue(coverage.skippedPages.isEmpty())
        assertTrue(coverage.promptLine().contains("all 1 page"))
    }

    @Test
    fun unparseableOrEncryptedPdfCoverageIsUnknownNotInvented() {
        assertFalse(PdfCoverageAnalyzer.analyze("not a pdf at all......".toByteArray()).known)
        val encrypted = pdf(listOf("1 0 obj\n<< /Encrypt 2 0 R >>\nendobj"))
        assertFalse(PdfCoverageAnalyzer.analyze(encrypted).known)
        assertTrue(PdfCoverageAnalyzer.analyze(encrypted).promptLine().contains("unknown"))
    }
}
