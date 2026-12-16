package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.McpClient.CONNECT_TIMEOUT_MS
import com.notcherry.lfm3pocket.McpClient.MAX_RESPONSE_BYTES
import com.notcherry.lfm3pocket.McpClient.MAX_SSE_LINE_BYTES
import com.notcherry.lfm3pocket.McpClient.MAX_SSE_PING_REPLIES
import com.notcherry.lfm3pocket.McpClient.McpSession
import com.notcherry.lfm3pocket.McpClient.READ_TIMEOUT_MS
import com.notcherry.lfm3pocket.McpClient.SSE_DEFAULT_RETRY_MS
import com.notcherry.lfm3pocket.McpClient.SSE_MAX_RETRY_MS
import com.notcherry.lfm3pocket.McpClient.SSE_RESUME_MAX_ATTEMPTS
import com.notcherry.lfm3pocket.McpClient.SseParseResult
import com.notcherry.lfm3pocket.McpClient.SseSideChannel
import com.notcherry.lfm3pocket.McpClient.isClientJsonRpcResponse
import com.notcherry.lfm3pocket.McpClient.jsonRpcIdMatchesClientRequest
import com.notcherry.lfm3pocket.McpClient.openConnection
import com.notcherry.lfm3pocket.McpClient.readBounded
import com.notcherry.lfm3pocket.McpClient.toCompactJson
import com.notcherry.lfm3pocket.McpClient.truncate
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * SSE transport for [McpClient]: incremental `text/event-stream` parsing, resume via
 * `Last-Event-ID`, and best-effort replies to server `ping` requests.
 *
 * Split out of McpClient verbatim (ADR 0070 file-size limit); behavior preserved.
 */
@Suppress("TooManyFunctions")
internal object McpSseTransport {
    @Throws(IOException::class)
    @Suppress("LongMethod", "LongParameterList", "NestedBlockDepth", "ThrowsCount")
    internal fun resumeSseForResponse(
        server: McpServerConfig,
        session: McpSession,
        lastEventId: String,
        retryMs: Long,
        expectedId: Long,
        deadlineNanos: Long,
    ): Map<String, Any?> {
        var resumeFrom = lastEventId
        var waitMs = if (retryMs > 0) retryMs else SSE_DEFAULT_RETRY_MS
        var attempt = 0
        while (attempt < SSE_RESUME_MAX_ATTEMPTS) {
            attempt++
            enforceDeadline(deadlineNanos, "MCP SSE resume")
            sleepBeforeSseRetry(waitMs, deadlineNanos)
            val remainingMs = remainingDeadlineMs(deadlineNanos)
            if (remainingMs <= 0L) {
                throw IOException("MCP SSE resume timed out after $READ_TIMEOUT_MS ms.")
            }
            val conn = openConnection(server, "GET", session)
            conn.connectTimeout = maxOf(1L, minOf(CONNECT_TIMEOUT_MS.toLong(), remainingMs)).toInt()
            conn.readTimeout = maxOf(1L, minOf(READ_TIMEOUT_MS.toLong(), remainingMs)).toInt()
            conn.setRequestProperty("Last-Event-ID", resumeFrom)
            conn.setRequestProperty("Accept", "text/event-stream")
            try {
                val code = conn.responseCode
                val stream = if (code in 200 until 300) conn.inputStream else conn.errorStream
                if (code < 200 || code >= 300) {
                    val body = readBounded(stream, MAX_RESPONSE_BYTES)
                    throw IOException(
                        "MCP SSE resume returned HTTP " + code +
                            if (body.isEmpty()) "" else ": " + truncate(body, 160),
                    )
                }
                val contentType = (conn.contentType ?: "").lowercase(Locale.ROOT)
                if (!contentType.contains("text/event-stream")) {
                    throw IOException("MCP SSE resume expected text/event-stream.")
                }
                val side = SseSideChannel(server, session)
                val parsed = readSseUntilResponse(
                    stream,
                    expectedId,
                    MAX_RESPONSE_BYTES,
                    deadlineNanos,
                    side,
                )
                if (parsed.responseJson != null) {
                    return parsed.responseJson
                }
                if (!parsed.lastEventId.isNullOrEmpty()) {
                    resumeFrom = parsed.lastEventId
                    if (parsed.retryMs > 0) {
                        waitMs = parsed.retryMs
                    }
                    continue
                }
                throw IOException("MCP SSE resume stream ended before JSON-RPC response id=$expectedId.")
            } finally {
                conn.disconnect()
            }
        }
        throw IOException(
            "MCP SSE resume exhausted $SSE_RESUME_MAX_ATTEMPTS attempts without JSON-RPC response id=$expectedId.",
        )
    }

    @Throws(IOException::class)
    @Suppress(
        "LongMethod",
        "CyclomaticComplexMethod",
        "NestedBlockDepth",
        "ReturnCount",
        "LoopWithTooManyJumpStatements",
    )
    internal fun readSseUntilResponse(
        input: InputStream?,
        expectedId: Long,
        maxBytes: Int,
        deadlineNanos: Long,
        side: SseSideChannel?,
    ): SseParseResult {
        if (input == null) {
            return SseParseResult(null, null, 0L)
        }
        val pushback = PushbackInputStream(BufferedInputStream(input, 4096), 1)
        val dataBuffer = StringBuilder()
        var lastEventId: String? = null
        var lastRetryMs = 0L
        var totalBytes = 0

        while (true) {
            enforceDeadline(deadlineNanos, "MCP SSE read")
            val line = readBoundedSseLine(pushback, MAX_SSE_LINE_BYTES, maxBytes, totalBytes, deadlineNanos)
                ?: break
            val lineBytes = line.toByteArray(StandardCharsets.UTF_8).size + 1
            totalBytes += lineBytes
            if (totalBytes > maxBytes) {
                throw IOException("MCP SSE stream exceeded ${maxBytes / 1024} KB limit.")
            }
            if (line.isEmpty()) {
                if (dataBuffer.isNotEmpty()) {
                    val data = dataBuffer.toString()
                    dataBuffer.setLength(0)
                    val rpc = tryParseJsonRpc(data)
                    if (rpc != null) {
                        if (isClientJsonRpcResponse(rpc) &&
                            jsonRpcIdMatchesClientRequest(rpc["id"], expectedId)
                        ) {
                            return SseParseResult(rpc, lastEventId, lastRetryMs)
                        }
                        maybeHandleServerJsonRpc(side, rpc)
                    }
                }
                continue
            }
            if (line.startsWith(":")) {
                continue
            }
            val colon = line.indexOf(':')
            val field = if (colon >= 0) line.substring(0, colon) else line
            val value = if (colon >= 0) stripSseValue(line.substring(colon + 1)) else ""
            when {
                field == "data" -> {
                    if (dataBuffer.isNotEmpty()) dataBuffer.append('\n')
                    dataBuffer.append(value)
                }
                field == "id" && isValidEventId(value) -> lastEventId = value
                field == "retry" -> lastRetryMs = parseSseRetryField(value)
            }
        }
        if (dataBuffer.isNotEmpty()) {
            val rpc = tryParseJsonRpc(dataBuffer.toString())
            if (rpc != null) {
                if (isClientJsonRpcResponse(rpc) &&
                    jsonRpcIdMatchesClientRequest(rpc["id"], expectedId)
                ) {
                    return SseParseResult(rpc, lastEventId, lastRetryMs)
                }
                maybeHandleServerJsonRpc(side, rpc)
            }
        }
        return SseParseResult(null, lastEventId, lastRetryMs)
    }

    /** Reads one SSE line (LF, CRLF, or CR) without buffering an unbounded line in memory. */
    @Throws(IOException::class)
    @Suppress("LongParameterList", "ReturnCount")
    private fun readBoundedSseLine(
        input: PushbackInputStream,
        maxLineBytes: Int,
        maxTotalBytes: Int,
        totalBytesSoFar: Int,
        deadlineNanos: Long,
    ): String? {
        val line = ByteArrayOutputStream()
        var readCount = 0
        while (true) {
            if ((readCount++ and 0xFF) == 0) {
                enforceDeadline(deadlineNanos, "MCP SSE read")
            }
            val b = input.read()
            if (b == -1) {
                if (line.size() == 0) return null
                return String(line.toByteArray(), StandardCharsets.UTF_8)
            }
            if (b == '\n'.code) {
                return String(line.toByteArray(), StandardCharsets.UTF_8)
            }
            if (b == '\r'.code) {
                val next = input.read()
                if (next != -1 && next != '\n'.code) {
                    input.unread(next)
                }
                return String(line.toByteArray(), StandardCharsets.UTF_8)
            }
            if (line.size() >= maxLineBytes) {
                throw IOException("MCP SSE line exceeded ${maxLineBytes / 1024} KB limit.")
            }
            if (totalBytesSoFar + line.size() + 1 > maxTotalBytes) {
                throw IOException("MCP SSE stream exceeded ${maxTotalBytes / 1024} KB limit.")
            }
            line.write(b)
        }
    }

    @Suppress("ReturnCount")
    private fun isValidEventId(value: String?): Boolean {
        if (value.isNullOrEmpty() || value.length > 1024) return false
        for (c in value) {
            if (c.code < 0x20 || c.code == 0x7f) return false
        }
        return true
    }

    private fun parseSseRetryField(value: String): Long {
        return try {
            val ms = value.trim { it <= ' ' }.toLong()
            if (ms < 0) 0L else minOf(ms, SSE_MAX_RETRY_MS)
        } catch (e: NumberFormatException) {
            0L
        }
    }

    private fun remainingDeadlineMs(deadlineNanos: Long): Long {
        val remainingNanos = deadlineNanos - System.nanoTime()
        if (remainingNanos <= 0L) return 0L
        return TimeUnit.NANOSECONDS.toMillis(remainingNanos)
    }

    @Throws(IOException::class)
    private fun enforceDeadline(deadlineNanos: Long, phase: String) {
        if (System.nanoTime() - deadlineNanos > 0L) {
            throw IOException("$phase timed out after $READ_TIMEOUT_MS ms.")
        }
    }

    @Throws(IOException::class)
    private fun sleepBeforeSseRetry(retryMs: Long, deadlineNanos: Long) {
        if (retryMs <= 0) return
        val remaining = remainingDeadlineMs(deadlineNanos)
        if (remaining <= 0) {
            throw IOException("MCP SSE resume timed out before retry backoff.")
        }
        val sleepMs = minOf(retryMs, remaining)
        try {
            Thread.sleep(sleepMs)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("MCP SSE retry interrupted.")
        }
    }

    @Suppress("ReturnCount", "SwallowedException")
    private fun maybeHandleServerJsonRpc(side: SseSideChannel?, rpc: Map<String, Any?>?) {
        if (side?.server == null || side.session == null || rpc == null) return
        if (side.pingRepliesSent >= MAX_SSE_PING_REPLIES) return
        if (!rpc.containsKey("method") || !rpc.containsKey("id")) return
        val reqId = rpc["id"] ?: return
        val method = rpc["method"]
        if (method !is String || method != "ping") return
        side.pingRepliesSent++
        val resp = LinkedHashMap<String, Any?>()
        resp["jsonrpc"] = "2.0"
        resp["id"] = reqId
        resp["result"] = LinkedHashMap<String, Any?>()
        try {
            postServerJsonRpcResponseBestEffort(side.server, side.session, toCompactJson(resp))
        } catch (ignored: IOException) {
            // Best effort, as before.
        }
    }

    @Throws(IOException::class)
    private fun postServerJsonRpcResponseBestEffort(
        server: McpServerConfig,
        session: McpSession,
        payload: String,
    ) {
        val conn = openConnection(server, "POST", session)
        try {
            val bytes = payload.toByteArray(StandardCharsets.UTF_8)
            conn.outputStream.use { out -> out.write(bytes) }
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }

    @Suppress("ReturnCount")
    private fun stripSseValue(value: String): String {
        if (value.isEmpty()) return ""
        if (value[0] == ' ') return value.substring(1)
        return value
    }

    @Suppress("UNCHECKED_CAST", "ReturnCount", "SwallowedException")
    private fun tryParseJsonRpc(data: String?): Map<String, Any?>? {
        if (data == null) return null
        val trimmed = data.trim { it <= ' ' }
        if (trimmed.isEmpty() || trimmed[0] != '{') return null
        try {
            val parsed = StrictToolJson.parseBounded(trimmed, MAX_RESPONSE_BYTES, 12, 256)
            if (parsed is Map<*, *>) {
                return parsed as Map<String, Any?>
            }
        } catch (ignored: RuntimeException) {
            // Unparseable SSE payloads are ignored, as before.
        }
        return null
    }
}
