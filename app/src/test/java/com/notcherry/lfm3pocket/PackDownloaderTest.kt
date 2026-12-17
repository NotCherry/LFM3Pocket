package com.notcherry.lfm3pocket

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.LongSupplier

class PackDownloaderTest {
    @Test
    fun writeAndVerifyAcceptsMatchingShaAndReportsProgress() {
        val payload = "hanami-pack".toByteArray()
        val target = File.createTempFile("pack", ".bin")
        target.delete()
        val progress = mutableListOf<Pair<Long, Long>>()
        val callback = object : CactusWhistleModelDownloader.Progress {
            override fun onFile(name: String, written: Long, total: Long) {
                progress.add(written to total)
            }

            override fun onDone(modelFile: File) = Unit

            override fun onError(message: String) = Unit
        }
        PackDownloader.writeAndVerifySha256(
            ByteArrayInputStream(payload),
            sha256(payload),
            "pack.bin",
            target,
            payload.size.toLong(),
            callback,
            LongSupplier { 0L },
            null,
        )
        assertTrue(target.readBytes().contentEquals(payload))
        assertEquals(payload.size.toLong(), progress.last().first)
        target.delete()
    }

    @Test
    fun writeAndVerifyDeletesTargetOnShaMismatch() {
        val target = File.createTempFile("pack", ".bin")
        assertThrows(IllegalStateException::class.java) {
            PackDownloader.writeAndVerifySha256(
                ByteArrayInputStream("x".toByteArray()),
                "0".repeat(64),
                "pack.bin",
                target,
                1L,
                null,
                LongSupplier { 0L },
                null,
            )
        }
        assertTrue(!target.exists())
    }

    @Test
    fun downloadFlowPropagatesConnectionFailure() = runTest {
        val target = File.createTempFile("pack", ".bin")
        val spec = PackDownloadSpec(
            url = "http://127.0.0.1:1/pack.bin",
            expectedSha256 = "0".repeat(64),
            displayName = "pack.bin",
            target = target,
        )
        var failed = false
        try {
            PackDownloader.downloadFlow(spec).toList()
        } catch (expected: Exception) {
            failed = true
        }
        assertTrue(failed)
        target.delete()
    }


    @Test
    fun downloadVerifiedPackCommitsSkipsAndDiscardsPartialsOnError() {
        val dir = java.nio.file.Files.createTempDirectory("verified-pack").toFile()
        val payload = "verified-bytes".toByteArray()
        val artifact = VerifiedPackArtifact(
            fileName = "model.onnx",
            downloadUrl = "https://example.invalid/model.onnx",
            expectedBytes = payload.size.toLong(),
            sha256 = sha256(payload),
        )
        fun spec(artifacts: List<VerifiedPackArtifact>) = VerifiedPackSpec(
            dir = dir,
            artifacts = artifacts,
            discardPartialNames = artifacts.map { it.fileName },
            markerFile = File(dir, ".complete"),
            markerErrorMessage = "marker failed",
            revisionFile = File(dir, ".revision"),
            revisionPin = "rev-1",
        )
        var opens = 0
        val progress = mutableListOf<Long>()
        PackDownloader.downloadVerifiedPack(
            spec = spec(listOf(artifact)),
            cancelled = AtomicBoolean(false),
            openStream = { opens++; ByteArrayInputStream(payload) to {} },
            onProgress = { done, _, _ -> progress.add(done) },
        )
        assertTrue(File(dir, ".complete").exists())
        assertEquals("rev-1", File(dir, ".revision").readText())
        assertTrue(File(dir, "model.onnx").readBytes().contentEquals(payload))
        assertEquals(payload.size.toLong(), progress.last())

        // Already-verified file is skipped without opening a stream.
        PackDownloader.downloadVerifiedPack(
            spec = spec(listOf(artifact)),
            cancelled = AtomicBoolean(false),
            openStream = { opens++; ByteArrayInputStream(payload) to {} },
            onProgress = { _, _, _ -> },
        )
        assertEquals(1, opens)

        // SHA mismatch: error, partial discarded, target and marker untouched.
        File(dir, ".complete").delete()
        val bad = artifact.copy(fileName = "bad.onnx", sha256 = "0".repeat(64))
        assertThrows(java.io.IOException::class.java) {
            PackDownloader.downloadVerifiedPack(
                spec = spec(listOf(bad)),
                cancelled = AtomicBoolean(false),
                openStream = { ByteArrayInputStream(payload) to {} },
                onProgress = { _, _, _ -> },
            )
        }
        assertTrue(!File(dir, "bad.onnx").exists())
        assertTrue(!File(dir, "bad.onnx.partial").exists())
        assertTrue(!File(dir, ".complete").exists())
        dir.deleteRecursively()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
