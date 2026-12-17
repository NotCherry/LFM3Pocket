package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest

class ResumablePackDownloadTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val modelPayload = ByteArray(1_000) { (it % 251).toByte() }
    private val projectorPayload = ByteArray(400) { (it % 241).toByte() }
    private val payloads = mapOf("model.gguf" to modelPayload, "mmproj.gguf" to projectorPayload)

    private fun artifacts() = payloads.map { (name, payload) ->
        VerifiedPackArtifact(name, "https://example.invalid/$name", payload.size.toLong(), sha256(payload))
    }

    /** Fake server honoring Range unless [ignoreRange]; records requested offsets. */
    private inner class FakeServer(
        private val ignoreRange: Boolean = false,
        private val truncateTo: Int = Int.MAX_VALUE,
    ) : ResumablePackDownload.Opener {
        val offsets = mutableListOf<Pair<String, Long>>()

        override fun open(
            artifact: VerifiedPackArtifact,
            offsetBytes: Long,
        ): ResumablePackDownload.Response {
            offsets.add(artifact.fileName to offsetBytes)
            val payload = payloads.getValue(artifact.fileName)
            val from = if (ignoreRange) 0 else offsetBytes.toInt()
            val slice = payload.copyOfRange(from, minOf(payload.size, from + minOf(truncateTo, payload.size)))
            val status = if (offsetBytes > 0L && !ignoreRange) 206 else 200
            return ResumablePackDownload.Response(status, ByteArrayInputStream(slice)) {}
        }
    }

    private fun download(
        dir: File,
        opener: ResumablePackDownload.Opener,
        cancel: ModelDownloadCancelToken? = null,
    ) = ResumablePackDownload.download(dir, artifacts(), cancel, opener = opener) { _, _, _ -> }

    @Test
    fun freshDownloadCommitsBothArtifactsWithOverallProgress() {
        val dir = folder.newFolder("models")
        val progress = mutableListOf<Pair<Long, Long>>()
        ResumablePackDownload.download(dir, artifacts(), null, opener = FakeServer()) { w, t, _ ->
            progress.add(w to t)
        }
        assertTrue(File(dir, "model.gguf").readBytes().contentEquals(modelPayload))
        assertTrue(File(dir, "mmproj.gguf").readBytes().contentEquals(projectorPayload))
        assertFalse(File(dir, "model.gguf.partial").exists())
        assertEquals(1_400L to 1_400L, progress.last())
    }

    @Test
    fun resumeContinuesFromPartialOffsetAndRangeIgnoredRestarts() {
        val dir = folder.newFolder("models")
        File(dir, "model.gguf.partial").writeBytes(modelPayload.copyOfRange(0, 400))
        val server = FakeServer()
        download(dir, server)
        assertEquals(listOf("model.gguf" to 400L, "mmproj.gguf" to 0L), server.offsets)
        assertTrue(File(dir, "model.gguf").readBytes().contentEquals(modelPayload))

        val dir2 = folder.newFolder("models2")
        File(dir2, "model.gguf.partial").writeBytes(modelPayload.copyOfRange(0, 400))
        download(dir2, FakeServer(ignoreRange = true))
        assertTrue(File(dir2, "model.gguf").readBytes().contentEquals(modelPayload))
    }

    @Test
    fun interruptedDownloadKeepsPartialAndNextRunResumes() {
        val dir = folder.newFolder("models")
        assertThrows(PackInterruptedException::class.java) {
            download(dir, FakeServer(truncateTo = 300))
        }
        assertEquals(300L, File(dir, "model.gguf.partial").length())
        val server = FakeServer()
        download(dir, server)
        assertEquals("model.gguf" to 300L, server.offsets.first())
        assertTrue(File(dir, "model.gguf").readBytes().contentEquals(modelPayload))
    }

    @Test
    fun recommendedPackMapsManifestVariantToVerifiedArtifacts() {
        val variant = RecommendedModelManifest.OMNI_Q4_K_M
        val artifacts = RecommendedModelPack.artifacts(variant)
        assertEquals(1_391_216_800L, variant.totalBytes)
        assertEquals(listOf(1_099_630_080L, 291_586_720L), artifacts.map { it.expectedBytes })
        for (artifact in artifacts) {
            assertTrue(artifact.sha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue(
                artifact.downloadUrl.startsWith(
                    "https://huggingface.co/LiquidAI/LFM3-Omni-2B-GGUF/resolve/" +
                        RecommendedModelManifest.OMNI_HF_REVISION + "/",
                ),
            )
            assertTrue(artifact.downloadUrl.endsWith("/" + artifact.fileName))
        }
        val filesDir = folder.newFolder("files")
        assertEquals(
            "LFM3-Omni-2B-Q4_K_M.gguf",
            RecommendedModelPack.modelFile(filesDir, variant).name,
        )
        assertEquals(
            "mmproj-LFM3-Omni-2B-Q4_K_M.gguf",
            RecommendedModelPack.projectorFile(filesDir, variant)?.name,
        )
    }

    private fun sha256(payload: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
}
