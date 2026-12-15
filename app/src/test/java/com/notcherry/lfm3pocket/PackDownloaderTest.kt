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

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
