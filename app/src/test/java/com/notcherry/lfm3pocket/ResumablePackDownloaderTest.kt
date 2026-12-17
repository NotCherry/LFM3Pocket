package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.function.LongSupplier

class ResumablePackDownloaderTest {
    @Test
    fun resumesWith206AndVerifiesFullSha256() {
        val payload = "0123456789abcdef-hanami-resume-payload".toByteArray()
        val split = 10
        val target = File.createTempFile("res-206", ".partial")
        target.writeBytes(payload.copyOfRange(0, split))
        var seenRange: String? = null
        withHttpServer { range ->
            seenRange = range
            val rest = payload.copyOfRange(split, payload.size)
            HttpResponse(
                statusLine = "HTTP/1.1 206 Partial Content",
                headers = mapOf("Content-Range" to "bytes $split-${payload.size - 1}/${payload.size}"),
                body = rest,
            )
        }.use { port ->
            val spec = PackDownloadSpec(
                url = "http://127.0.0.1:$port/file",
                expectedSha256 = sha256(payload),
                displayName = "file",
                target = target,
                totalFallbackBytes = payload.size.toLong(),
            )
            ResumablePackDownloader.download(spec, null, LongSupplier { 0L }, null)
            assertEquals("bytes=$split-", seenRange)
            assertTrue(target.readBytes().contentEquals(payload))
        }
        target.delete()
    }

    @Test
    fun retriesFromZeroOn416AndHandles200Fallback() {
        val payload = "fresh-full-payload-data".toByteArray()
        val target = File.createTempFile("res-416", ".partial")
        target.writeBytes("stale-oversized-bytes-0123456789".toByteArray())
        var attempts = 0
        withHttpServer { range ->
            attempts++
            if (attempts == 1 && range != null) {
                HttpResponse("HTTP/1.1 416 Range Not Satisfiable", emptyMap(), ByteArray(0))
            } else {
                HttpResponse("HTTP/1.1 200 OK", emptyMap(), payload)
            }
        }.use { port ->
            val spec = PackDownloadSpec(
                url = "http://127.0.0.1:$port/file",
                expectedSha256 = sha256(payload),
                displayName = "file",
                target = target,
                totalFallbackBytes = payload.size.toLong(),
            )
            ResumablePackDownloader.download(spec, null, LongSupplier { 0L }, null)
            assertEquals(2, attempts)
            assertTrue(target.readBytes().contentEquals(payload))
        }
        target.delete()
    }

    @Test
    fun throwsPackShaMismatchAndDeletesPartialFile() {
        val payload = "corrupted-bytes".toByteArray()
        val target = File.createTempFile("res-sha", ".partial")
        withHttpServer {
            HttpResponse("HTTP/1.1 200 OK", emptyMap(), payload)
        }.use { port ->
            val spec = PackDownloadSpec(
                url = "http://127.0.0.1:$port/file",
                expectedSha256 = "0".repeat(64),
                displayName = "file",
                target = target,
                totalFallbackBytes = payload.size.toLong(),
            )
            assertThrows(PackShaMismatchException::class.java) {
                ResumablePackDownloader.download(spec, null, LongSupplier { 0L }, null)
            }
            assertFalse("Corrupt partial must be removed", target.exists())
        }
    }

    @Test
    fun skipsNetworkWhenExistingPartialMatchesSizeAndSha256() {
        val payload = "already-complete-file".toByteArray()
        val target = File.createTempFile("res-done", ".partial")
        target.writeBytes(payload)
        val spec = PackDownloadSpec(
            url = "http://127.0.0.1:1/unreachable",
            expectedSha256 = sha256(payload),
            displayName = "file",
            target = target,
            totalFallbackBytes = payload.size.toLong(),
        )
        ResumablePackDownloader.download(spec, null, LongSupplier { 0L }, null)
        assertTrue(target.readBytes().contentEquals(payload))
        target.delete()
    }

    @Test
    fun truncatedBodyKeepsPartialForResumeInsteadOfDeletingIt() {
        val payload = "0123456789abcdef-hanami-truncated-payload".toByteArray()
        val target = File.createTempFile("res-trunc", ".partial")
        target.delete()
        withHttpServer {
            HttpResponse("HTTP/1.1 200 OK", emptyMap(), payload.copyOfRange(0, 10))
        }.use { port ->
            val spec = PackDownloadSpec(
                url = "http://127.0.0.1:$port/file",
                expectedSha256 = sha256(payload),
                displayName = "file",
                target = target,
                totalFallbackBytes = payload.size.toLong(),
            )
            assertThrows(java.io.IOException::class.java) {
                ResumablePackDownloader.download(spec, null, LongSupplier { 0L }, null)
            }
            assertTrue("Interrupted partial must be kept for resume", target.isFile)
            assertEquals(10L, target.length())
        }
        target.delete()
    }

    private data class HttpResponse(
        val statusLine: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    private class TestServer(private val server: ServerSocket, private val worker: Thread) : AutoCloseable {
        val port: Int = server.localPort

        inline fun use(block: (Int) -> Unit) {
            try {
                block(port)
            } finally {
                close()
            }
        }

        override fun close() {
            server.close()
            worker.join(2_000)
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun withHttpServer(handler: (rangeHeader: String?) -> HttpResponse): TestServer {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = Thread {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                socket.use { handleClient(it, handler) }
            }
        }
        worker.isDaemon = true
        worker.start()
        return TestServer(server, worker)
    }

    @Suppress("LoopWithTooManyJumpStatements")
    private fun handleClient(
        client: java.net.Socket,
        handler: (rangeHeader: String?) -> HttpResponse,
    ) {
        val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII))
        var range: String? = null
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Range:", ignoreCase = true)) {
                range = line.substringAfter(':').trim()
            }
        }
        val resp = handler(range)
        val head = buildString {
            append(resp.statusLine).append("\r\n")
            append("Content-Length: ").append(resp.body.size).append("\r\n")
            append("Connection: close\r\n")
            for ((k, v) in resp.headers) append(k).append(": ").append(v).append("\r\n")
            append("\r\n")
        }
        val out = client.getOutputStream()
        out.write(head.toByteArray(StandardCharsets.US_ASCII))
        out.write(resp.body)
        out.flush()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
