package com.notcherry.lfm3pocket

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.LongSupplier
import java.util.zip.Deflater
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsAndPdfPerfSafetyTest {
    @After
    fun tearDown() {
        ModelDownloadCoordinator.resetForTests()
        RecommendedModelDownloadTask.resetForTests()
        ModelDownloadProgressRelay.setListener(ModelDownloadKind.CACTUS_WHISTLE, null)
        ModelDownloadProgressRelay.setListener(ModelDownloadKind.RECOMMENDED_LFM3, null)
    }

    @Test
    fun coordinatorReportsAnyActiveOrQueuedAcrossKinds() {
        assertFalse(ModelDownloadCoordinator.isAnyActiveOrQueued())
        ModelDownloadCoordinator.markQueued(ModelDownloadKind.CACTUS_WHISTLE)
        assertTrue(ModelDownloadCoordinator.isAnyActiveOrQueued())
        assertTrue(ModelDownloadCoordinator.isActiveOrQueued(ModelDownloadKind.CACTUS_WHISTLE))
        assertFalse(ModelDownloadCoordinator.isActiveOrQueued(ModelDownloadKind.RECOMMENDED_LFM3))
        ModelDownloadCoordinator.clearQueued(ModelDownloadKind.CACTUS_WHISTLE)
        assertFalse(ModelDownloadCoordinator.isAnyActiveOrQueued())
    }

    @Test
    fun progressRelayIsolatesListenersByKind() {
        val whistleCalls = AtomicInteger()
        val recommendedCalls = AtomicInteger()
        ModelDownloadProgressRelay.setListener(ModelDownloadKind.CACTUS_WHISTLE) { _, _, _ ->
            whistleCalls.incrementAndGet()
        }
        ModelDownloadProgressRelay.setListener(ModelDownloadKind.RECOMMENDED_LFM3) { _, _, _ ->
            recommendedCalls.incrementAndGet()
        }

        ModelDownloadProgressRelay.onProgress(ModelDownloadKind.CACTUS_WHISTLE, "w", 10, 100)
        assertEquals(1, whistleCalls.get())
        assertEquals(0, recommendedCalls.get())

        // Clearing one kind must not drop the other kind's listener.
        ModelDownloadProgressRelay.setListener(ModelDownloadKind.CACTUS_WHISTLE, null)
        ModelDownloadProgressRelay.onProgress(ModelDownloadKind.CACTUS_WHISTLE, "w", 20, 100)
        ModelDownloadProgressRelay.onProgress(ModelDownloadKind.RECOMMENDED_LFM3, "r", 50, 100)
        assertEquals(1, whistleCalls.get())
        assertEquals(1, recommendedCalls.get())
    }

    @Test
    fun recommendedTaskResetsToIdleOnSystemStopAndCancelIoExceptionAndReportsUiError() {
        val dir = Files.createTempDirectory("rec-dl-stop").toFile()
        val variant = RecommendedModelManifest.TEXT_QAD_Q4_0

        // System stop (ModelDownloadCancelledException without notifyUiCancelled).
        val systemStopTask = RecommendedModelDownloadTask(
            modelsDir = dir,
            variantProvider = { variant },
            fetch = { _, _, _, token ->
                token?.requestSystemStop()
                token?.throwIfCancelled()
            },
            onPublished = { _, _, _ -> "unused" },
            clock = LongSupplier { 1_000L },
        )
        assertEquals(
            ModelDownloadCoordinator.Result.STOPPED,
            ModelDownloadCoordinator.run(systemStopTask, ModelDownloadCancelToken()),
        )
        assertEquals(RecommendedDownloadState.Idle, RecommendedModelDownloadTask.state.value)

        // IOException raised after cancellation maps to STOPPED + Idle (not Failed).
        val cancelIoTask = RecommendedModelDownloadTask(
            modelsDir = dir,
            variantProvider = { variant },
            fetch = { _, _, _, token ->
                token?.requestSystemStop()
                throw IOException("socket aborted")
            },
            onPublished = { _, _, _ -> "unused" },
            clock = LongSupplier { 2_000L },
        )
        assertEquals(
            ModelDownloadCoordinator.Result.STOPPED,
            ModelDownloadCoordinator.run(cancelIoTask, ModelDownloadCancelToken()),
        )
        assertEquals(RecommendedDownloadState.Idle, RecommendedModelDownloadTask.state.value)

        // notifyUiError transitions Idle -> Failed (never silently dropped).
        cancelIoTask.notifyUiError("foreground failed")
        val failed = RecommendedModelDownloadTask.state.value as RecommendedDownloadState.Failed
        assertEquals(DownloadErrorKind.UNKNOWN, failed.kind)
    }

    @Test
    fun pdfCoverageRespectsCancellationSkipsImagesAndInflatesFlateText() {
        val content = "BT /F1 12 Tf (Hello Hanami) Tj ET"
        val deflated = deflate(content.toByteArray(StandardCharsets.ISO_8859_1))
        val pdfBytes = buildPdfWithFlateTextAndImage(deflated)

        val cancelled = AtomicBoolean(true)
        assertFalse(PdfCoverageAnalyzer.analyze(pdfBytes, cancelled).known)

        val report = PdfCoverageAnalyzer.analyze(pdfBytes, AtomicBoolean(false))
        assertTrue(report.known)
        assertEquals(2, report.totalPages)
        assertEquals(listOf(1), report.pagesWithText)
        assertEquals(listOf(2), report.skippedPages)
    }

    private fun deflate(input: ByteArray): ByteArray {
        val deflater = Deflater()
        return try {
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun buildPdfWithFlateTextAndImage(flateTextStream: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        fun write(s: String) = out.write(s.toByteArray(StandardCharsets.ISO_8859_1))
        write("%PDF-1.4\n")
        write("1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n")
        write("2 0 obj << /Type /Pages /Kids [3 0 R 5 0 R] /Count 2 >> endobj\n")
        write("3 0 obj << /Type /Page /Parent 2 0 R /Contents 4 0 R >> endobj\n")
        write("4 0 obj << /Filter /FlateDecode /Length ${flateTextStream.size} >>\nstream\n")
        out.write(flateTextStream)
        write("\nendstream\nendobj\n")
        write("5 0 obj << /Type /Page /Parent 2 0 R /Contents 6 0 R >> endobj\n")
        write("6 0 obj << /Subtype /Image /Filter /DCTDecode /Length 4 >>\nstream\n")
        write("fake\nendstream\nendobj\n")
        return out.toByteArray()
    }
}
