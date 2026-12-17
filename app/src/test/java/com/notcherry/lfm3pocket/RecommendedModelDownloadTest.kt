package com.notcherry.lfm3pocket

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.util.function.LongSupplier

class RecommendedModelDownloadTest {
    @After
    fun tearDown() {
        ModelDownloadCoordinator.resetForTests()
        RecommendedModelDownloadTask.resetForTests()
    }

    @Test
    fun etaEstimatorHandlesInitialSampleSteadyProgressAndResume() {
        val eta = DownloadEtaEstimator(alpha = 0.5)
        // First sample establishes baseline only (especially important on resume).
        assertNull(eta.update(downloadedBytes = 500_000L, totalBytes = 1_000_000L, nowMs = 1_000L))
        // After 1 second, 100 KB downloaded -> 100 KB/s, 400 KB left -> ~4 s.
        assertEquals(4L, eta.update(downloadedBytes = 600_000L, totalBytes = 1_000_000L, nowMs = 2_000L))
        // Window shorter than 200 ms keeps previous smoothed rate.
        assertEquals(4L, eta.update(downloadedBytes = 610_000L, totalBytes = 1_000_000L, nowMs = 2_050L))
        // Completed -> 0 s.
        assertEquals(0L, eta.update(downloadedBytes = 1_000_000L, totalBytes = 1_000_000L, nowMs = 6_000L))
    }

    @Test
    fun errorKindMapsThrowablesToHumanCategories() {
        assertEquals(DownloadErrorKind.SHA_MISMATCH, DownloadErrorKind.fromThrowable(PackShaMismatchException("bad")))
        assertEquals(DownloadErrorKind.NO_NETWORK, DownloadErrorKind.fromThrowable(UnknownHostException("offline")))
        assertEquals(DownloadErrorKind.INTERRUPTED, DownloadErrorKind.fromThrowable(SocketTimeoutException("timeout")))
        assertEquals(
            DownloadErrorKind.INSUFFICIENT_SPACE,
            DownloadErrorKind.fromThrowable(IOException("write failed: ENOSPC (No space left on device)")),
        )
        assertEquals(
            DownloadErrorKind.HTTP_ERROR,
            DownloadErrorKind.fromThrowable(IllegalStateException("f: HTTP 503")),
        )
        assertEquals(DownloadErrorKind.INTERRUPTED, DownloadErrorKind.fromThrowable(IOException("stream reset")))
        assertEquals(DownloadErrorKind.UNKNOWN, DownloadErrorKind.fromThrowable(RuntimeException("boom")))
    }

    @Test
    fun coordinatorPreservesPartialFileOnNetworkFailureAndDeletesOnUserCancel() {
        val dir = Files.createTempDirectory("rec-dl-partial").toFile()
        val variant = RecommendedModelManifest.TEXT_QAD_Q4_0
        val partial = RecommendedModelDownloadTask.partialFor(dir, variant.modelFile)
        val failingTask = RecommendedModelDownloadTask(
            modelsDir = dir,
            variantProvider = { variant },
            fetch = { spec, _, _, _ ->
                spec.target.parentFile?.mkdirs()
                spec.target.writeBytes("half".toByteArray())
                throw IOException("connection dropped")
            },
            onPublished = { _, _, _ -> "unused" },
            clock = LongSupplier { 1_000L },
        )
        val failedOutcome = ModelDownloadCoordinator.run(failingTask, ModelDownloadCancelToken())
        assertEquals(ModelDownloadCoordinator.Result.FAILED, failedOutcome)
        assertTrue("Partial must be preserved for HTTP Range resume", partial.isFile)
        val failedState = RecommendedModelDownloadTask.state.value as RecommendedDownloadState.Failed
        assertEquals(DownloadErrorKind.INTERRUPTED, failedState.kind)
        assertTrue(failedState.hasPartialFiles)

        val cancelToken = ModelDownloadCancelToken()
        val cancelTask = RecommendedModelDownloadTask(
            modelsDir = dir,
            variantProvider = { variant },
            fetch = { _, _, _, token ->
                token?.requestUserCancel()
                token?.throwIfCancelled()
            },
            onPublished = { _, _, _ -> "unused" },
            clock = LongSupplier { 2_000L },
        )
        val cancelOutcome = ModelDownloadCoordinator.run(cancelTask, cancelToken)
        assertEquals(ModelDownloadCoordinator.Result.CANCELLED, cancelOutcome)
        assertFalse("Explicit user cancel must discard partial", partial.exists())
        assertEquals(RecommendedDownloadState.Idle, RecommendedModelDownloadTask.state.value)
        dir.deleteRecursively()
    }

    @Test
    fun multiFileOmniDownloadsBothFilesPublishesAtomicallyAndCompletes() {
        val dir = Files.createTempDirectory("rec-dl-omni").toFile()
        val variant = RecommendedModelManifest.OMNI_Q4_K_M
        val fetched = mutableListOf<String>()
        var registeredModel: File? = null
        var registeredProj: File? = null
        val task = RecommendedModelDownloadTask(
            modelsDir = dir,
            variantProvider = { variant },
            fetch = { spec, progress, _, _ ->
                fetched.add(spec.errorName)
                spec.target.parentFile?.mkdirs()
                spec.target.writeBytes("GGUF-stub".toByteArray())
                progress?.onFile(spec.displayName, spec.totalFallbackBytes, spec.totalFallbackBytes)
            },
            onPublished = { _, model, proj ->
                registeredModel = model
                registeredProj = proj
                "model-123"
            },
            clock = LongSupplier { 1_000L },
        )
        val outcome = ModelDownloadCoordinator.run(task, ModelDownloadCancelToken())
        assertEquals(ModelDownloadCoordinator.Result.SUCCESS, outcome)
        assertEquals(
            listOf(variant.modelFile.fileName, variant.projectorFile?.fileName),
            fetched,
        )
        assertTrue(registeredModel?.isFile == true)
        assertTrue(registeredProj?.isFile == true)
        val done = RecommendedModelDownloadTask.state.value as RecommendedDownloadState.Completed
        assertEquals("model-123", done.modelId)
        assertEquals(variant.id, done.variantId)
        dir.deleteRecursively()
    }
}
