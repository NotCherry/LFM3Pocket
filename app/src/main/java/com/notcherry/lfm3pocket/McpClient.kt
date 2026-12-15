package com.notcherry.lfm3pocket

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Lightweight MCP Streamable HTTP (JSON-RPC 2.0) client — zero external SDK bloat,
 * 100% F-Droid compatible. Supports local Termux loopback servers, LAN homelabs (Home Assistant,
 * n8n, MetaMCP), and remote HTTPS MCP endpoints (Composio MCP, GitHub MCP, Notion MCP).
 *
 * Mechanical Java-to-Kotlin conversion (ADR 0070 stage 2); behavior preserved.
 * Coroutines/typed-JSON refactor is a separate follow-up PR.
 */
@Suppress("LargeClass", "TooManyFunctions")
object McpClient {
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val MAX_RESPONSE_BYTES = 512 * 1024
    private const val MAX_TOOLS_PER_SERVER = 64
    private const val MAX_TOOL_OUTPUT_CHARS = 12_000
    private const val SSE_RESUME_MAX_ATTEMPTS = 3
    private const val MAX_SSE_LINE_BYTES = 64 * 1024
    private const val MAX_SSE_PING_REPLIES = 4
    private const val SSE_DEFAULT_RETRY_MS = 1_000L
    private const val SSE_MAX_RETRY_MS = 8_000L

    /** Protocol version requested during `initialize`. */
    internal const val REQUEST_PROTOCOL_VERSION: String = "2025-11-25"

    private val SUPPORTED_PROTOCOL_VERSIONS = listOf("2025-11-25", "2025-06-18", "2025-03-26")

    /** Performs MCP `initialize` + `tools/list` and returns discovered tools. */
    @JvmStatic
    @Throws(IOException::class)
    @Suppress("UNCHECKED_CAST", "CyclomaticComplexMethod", "NestedBlockDepth", "LoopWithTooManyJumpStatements")
    fun listTools(server: McpServerConfig?): List<McpServerConfig.ToolDef> {
        val validated = validateServer(server)
        val session = initializeSession(validated)
        val body = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}"
        val resp = postJsonRpc(validated, session, body, 2)
        val result = requireResultObject(resp.json)
        val rawTools = result["tools"]
        if (rawTools !is List<*>) {
            return Collections.emptyList()
        }
        val out = ArrayList<McpServerConfig.ToolDef>()
        for (item in rawTools) {
            if (out.size >= MAX_TOOLS_PER_SERVER) break
            if (item !is Map<*, *>) continue
            val m = item as Map<String, Any?>
            val name = (m["name"] as? String)?.trim { it <= ' ' } ?: ""
            if (name.isEmpty()) continue
            val desc = (m["description"] as? String)?.trim { it <= ' ' } ?: ""
            val keys = ArrayList<String>()
            var schemaJson = "{\"type\":\"object\",\"properties\":{}}"
            val rawSchema = m["inputSchema"]
            if (rawSchema is Map<*, *>) {
                val schemaMap = rawSchema as Map<String, Any?>
                val props = schemaMap["properties"]
                if (props is Map<*, *>) {
                    for (k in props.keys) {
                        if (k is String && k.isNotEmpty() && keys.size < 24) {
                            keys.add(k)
                        }
                    }
                }
                schemaJson = toCompactJson(schemaMap)
                if (schemaJson.length > 2048) {
                    schemaJson = buildMinimalSchema(keys)
                }
            }
            val ann = parseToolAnnotations(m["annotations"])
            out.add(McpServerConfig.ToolDef(name, desc, keys, schemaJson, ann))
        }
        return out
    }

    /** Executes MCP `initialize` + `tools/call` and returns bounded text output. */
    @JvmStatic
    @Throws(IOException::class)
    fun callTool(
        server: McpServerConfig?,
        remoteToolName: String?,
        arguments: Map<String, Any?>?,
    ): AndroidActionExecutor.ActionResult {
        val validated = validateServer(server)
        val session = initializeSession(validated)
        val params = LinkedHashMap<String, Any?>()
        params["name"] = remoteToolName
        params["arguments"] = arguments ?: LinkedHashMap<String, Any?>()
        val req = LinkedHashMap<String, Any?>()
        req["jsonrpc"] = "2.0"
        req["id"] = 3
        req["method"] = "tools/call"
        req["params"] = params

        val resp = postJsonRpc(validated, session, toCompactJson(req), 3)
        val result = requireResultObject(resp.json)
        val isError = result["isError"] == true
        var text = extractContentText(result["content"])
        if (text.isEmpty() && result.containsKey("structuredContent")) {
            text = toCompactJson(result["structuredContent"])
        }
        if (text.length > MAX_TOOL_OUTPUT_CHARS) {
            text = text.substring(0, MAX_TOOL_OUTPUT_CHARS) + "… [truncated]"
        }
        if (isError) {
            return AndroidActionExecutor.ActionResult(
                false,
                "MCP_TOOL_ERROR",
                text.ifEmpty { "MCP tool reported an error." },
            )
        }
        return AndroidActionExecutor.ActionResult(
            true,
            "MCP_OK",
            "UNTRUSTED_MCP " + text.ifEmpty { "Tool completed with no text output." },
        )
    }

    @JvmStatic
    @Suppress("UNCHECKED_CAST")
    @JvmName("parseToolAnnotations")
    internal fun parseToolAnnotations(raw: Any?): McpServerConfig.ToolAnnotations {
        if (raw !is Map<*, *>) {
            return McpServerConfig.ToolAnnotations.EMPTY
        }
        val m = raw as Map<String, Any?>
        return McpServerConfig.ToolAnnotations(
            m["destructiveHint"] == true,
            m["readOnlyHint"] == true,
            m["idempotentHint"] == true,
            m["openWorldHint"] == true,
        )
    }

    @Throws(IOException::class)
    private fun validateServer(server: McpServerConfig?): McpServerConfig {
        if (server == null) throw IOException("Missing MCP server config")
        val err = McpEndpointPolicy.validationError(server.url, server.allowLanHttp)
        if (err != null) throw IOException(err)
        return server
    }

    internal class McpSession(sessionId: String?, protocolVersion: String?) {
        @JvmField
        val sessionId: String = sessionId ?: ""

        @JvmField
        val protocolVersion: String = protocolVersion ?: ""
    }

    @Throws(IOException::class)
    @Suppress("SwallowedException")
    private fun initializeSession(server: McpServerConfig): McpSession {
        val initBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{" +
            "\"protocolVersion\":\"" + REQUEST_PROTOCOL_VERSION + "\"," +
            "\"capabilities\":{}," +
            "\"clientInfo\":{\"name\":\"Hanami\",\"version\":\"1.0\"}}}"
        val init = postJsonRpc(server, null, initBody, 1)
        val result = requireResultObject(init.json)
        val negotiated = negotiateProtocolVersion(result["protocolVersion"])
        val session = McpSession(init.sessionId, negotiated)
        try {
            postNotificationBestEffort(
                server,
                session,
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
            )
        } catch (ignored: IOException) {
            // Best effort, as before.
        }
        return session
    }

    @JvmStatic
    @Throws(IOException::class)
    @Suppress("ThrowsCount")
    @JvmName("negotiateProtocolVersion")
    internal fun negotiateProtocolVersion(serverVersion: Any?): String {
        if (serverVersion !is String) {
            throw IOException("MCP server did not return a protocolVersion.")
        }
        val v = serverVersion.trim { it <= ' ' }
        if (v.isEmpty()) {
            throw IOException("MCP server returned an empty protocolVersion.")
        }
        if (v !in SUPPORTED_PROTOCOL_VERSIONS) {
            throw IOException(
                "Unsupported MCP protocol version negotiated by server: " + v +
                    " (supported: " + SUPPORTED_PROTOCOL_VERSIONS + ").",
            )
        }
        return v
    }

    private class RpcResponse(
        @JvmField val json: Map<String, Any?>,
        @JvmField val sessionId: String?,
    )

    @Throws(IOException::class)
    private fun postNotificationBestEffort(server: McpServerConfig, session: McpSession, payload: String) {
        val conn = openConnection(server, "POST", session)
        try {
            val bytes = payload.toByteArray(StandardCharsets.UTF_8)
            conn.outputStream.use { out -> out.write(bytes) }
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }

    @Throws(IOException::class)
    @Suppress("UNCHECKED_CAST", "LongMethod", "CyclomaticComplexMethod", "ThrowsCount", "SwallowedException")
    private fun postJsonRpc(
        server: McpServerConfig,
        session: McpSession?,
        payload: String,
        expectedId: Long,
    ): RpcResponse {
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(READ_TIMEOUT_MS.toLong())
        val conn = openConnection(server, "POST", session)
        try {
            val bytes = payload.toByteArray(StandardCharsets.UTF_8)
            conn.outputStream.use { out -> out.write(bytes) }
            val code = conn.responseCode
            var respSession = conn.getHeaderField("Mcp-Session-Id")
            if (respSession == null || respSession.trim { it <= ' ' }.isEmpty()) {
                respSession = session?.sessionId
            }
            val stream = if (code in 200 until 300) conn.inputStream else conn.errorStream
            if (code < 200 || code >= 300) {
                val body = readBounded(stream, MAX_RESPONSE_BYTES)
                throw IOException(
                    "MCP server returned HTTP " + code +
                        if (body.isEmpty()) "" else ": " + truncate(body, 160),
                )
            }
            val contentType = (conn.contentType ?: "").lowercase(Locale.ROOT)
            val activeSession = if (session == null) {
                McpSession(respSession, "")
            } else {
                McpSession(
                    if (!respSession.isNullOrEmpty()) respSession else session.sessionId,
                    session.protocolVersion,
                )
            }
            val json: Map<String, Any?>
            if (contentType.contains("text/event-stream")) {
                val side = SseSideChannel(server, activeSession)
                val parsed = readSseUntilResponse(
                    stream,
                    expectedId,
                    MAX_RESPONSE_BYTES,
                    deadlineNanos,
                    side,
                )
                json = when {
                    parsed.responseJson == null && !parsed.lastEventId.isNullOrEmpty() ->
                        resumeSseForResponse(
                            server,
                            activeSession,
                            parsed.lastEventId,
                            parsed.retryMs,
                            expectedId,
                            deadlineNanos,
                        )
                    parsed.responseJson == null ->
                        throw IOException("MCP SSE stream ended before JSON-RPC response id=$expectedId.")
                    else -> parsed.responseJson
                }
            } else {
                val body = readBounded(stream, MAX_RESPONSE_BYTES)
                val jsonText = body.trim { it <= ' ' }
                if (jsonText.isEmpty()) {
                    throw IOException("MCP server returned an empty JSON-RPC response.")
                }
                val parsed: Any?
                try {
                    parsed = StrictToolJson.parseBounded(jsonText, MAX_RESPONSE_BYTES, 12, 256)
                } catch (e: IllegalArgumentException) {
                    throw IOException("MCP server returned invalid or oversized JSON.")
                }
                if (parsed !is Map<*, *>) {
                    throw IOException("MCP server response must be a JSON object.")
                }
                val rpc = parsed as Map<String, Any?>
                if (!isClientJsonRpcResponse(rpc) || !jsonRpcIdMatchesClientRequest(rpc["id"], expectedId)) {
                    throw IOException("MCP server returned a non-response JSON-RPC message.")
                }
                json = rpc
            }
            return RpcResponse(json, respSession)
        } finally {
            conn.disconnect()
        }
    }

    @Throws(IOException::class)
    @Suppress("LongMethod", "LongParameterList", "NestedBlockDepth", "ThrowsCount")
    private fun resumeSseForResponse(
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

    internal class SseParseResult(
        @JvmField val responseJson: Map<String, Any?>?,
        @JvmField val lastEventId: String?,
        @JvmField val retryMs: Long,
    )

    internal class SseSideChannel(
        @JvmField val server: McpServerConfig?,
        @JvmField val session: McpSession?,
    ) {
        @JvmField
        var pingRepliesSent: Int = 0
    }

    @JvmStatic
    @Throws(IOException::class)
    @Suppress(
        "LongMethod",
        "CyclomaticComplexMethod",
        "NestedBlockDepth",
        "ReturnCount",
        "LoopWithTooManyJumpStatements",
    )
    @JvmName("readSseUntilResponse")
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

    @JvmStatic
    @JvmName("isClientJsonRpcResponse")
    internal fun isClientJsonRpcResponse(rpc: Map<String, Any?>?): Boolean {
        if (rpc == null || rpc.containsKey("method")) return false
        return rpc.containsKey("result") || rpc.containsKey("error")
    }

    /** Client sends integral numeric ids only; string ids must not match (JSON-RPC id type is significant). */
    @JvmStatic
    @Suppress("ReturnCount")
    @JvmName("jsonRpcIdMatchesClientRequest")
    internal fun jsonRpcIdMatchesClientRequest(id: Any?, expectedId: Long): Boolean {
        if (id !is Number) return false
        if (id is Double || id is Float) {
            val d = id.toDouble()
            if (!d.isFinite() || d != Math.rint(d)) return false
            if (d < Long.MIN_VALUE || d > Long.MAX_VALUE) return false
            return d.toLong() == expectedId
        }
        return id.toLong() == expectedId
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

    @Throws(IOException::class)
    private fun openConnection(
        server: McpServerConfig,
        method: String,
        session: McpSession?,
    ): HttpURLConnection {
        val conn = URL(server.url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.requestMethod = method
        if (method == "POST") {
            conn.doOutput = true
        }
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.setRequestProperty("Accept", "application/json, text/event-stream")
        conn.setRequestProperty("User-Agent", "Hanami/1.0 (Android; MCP-Client)")
        if (server.bearerToken.isNotEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + server.bearerToken)
        }
        if (session != null) {
            if (session.sessionId.isNotEmpty()) {
                conn.setRequestProperty("Mcp-Session-Id", session.sessionId)
            }
            if (session.protocolVersion.isNotEmpty()) {
                conn.setRequestProperty("MCP-Protocol-Version", session.protocolVersion)
            }
        }
        if (method == "POST") {
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        return conn
    }

    @Throws(IOException::class)
    @Suppress("UNCHECKED_CAST")
    private fun requireResultObject(rpc: Map<String, Any?>): Map<String, Any?> {
        val err = rpc["error"]
        if (err is Map<*, *>) {
            val msg = (err as Map<String, Any?>)["message"]
            throw IOException("MCP error: " + (msg?.toString() ?: err.toString()))
        }
        val result = rpc["result"]
        if (result !is Map<*, *>) {
            throw IOException("MCP response missing result object.")
        }
        return result as Map<String, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractContentText(rawContent: Any?): String {
        if (rawContent !is List<*>) return ""
        val sb = StringBuilder()
        for (item in rawContent) {
            if (item !is Map<*, *>) continue
            val m = item as Map<String, Any?>
            val text = m["text"]
            if (text is String && text.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(text)
            }
        }
        return sb.toString().trim { it <= ' ' }
    }

    @Throws(IOException::class)
    private fun readBounded(input: InputStream?, maxBytes: Int): String {
        if (input == null) return ""
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n == -1) break
            if (total + n > maxBytes) {
                throw IOException("MCP response exceeded ${maxBytes / 1024} KB limit.")
            }
            out.write(buf, 0, n)
            total += n
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    private fun buildMinimalSchema(keys: List<String>): String {
        val sb = StringBuilder("{\"type\":\"object\",\"properties\":{")
        for (i in keys.indices) {
            if (i > 0) sb.append(',')
            sb.append('"').append(CustomShortcut.escapeJson(keys[i])).append("\":{\"type\":\"string\"}")
        }
        sb.append("}}")
        return sb.toString()
    }

    @JvmStatic
    @Suppress("ReturnCount")
    @JvmName("toCompactJson")
    internal fun toCompactJson(value: Any?): String {
        if (value == null) return "null"
        if (value is Boolean || value is Number) return value.toString()
        if (value is String) return "\"" + CustomShortcut.escapeJson(value) + "\""
        if (value is Map<*, *>) {
            val sb = StringBuilder("{")
            var first = true
            for (entry in value.entries) {
                if (!first) sb.append(',')
                sb.append('"').append(CustomShortcut.escapeJson(entry.key?.toString() ?: "null")).append("\":")
                sb.append(toCompactJson(entry.value))
                first = false
            }
            return sb.append('}').toString()
        }
        if (value is List<*>) {
            val sb = StringBuilder("[")
            for (i in value.indices) {
                if (i > 0) sb.append(',')
                sb.append(toCompactJson(value[i]))
            }
            return sb.append(']').toString()
        }
        return "\"" + CustomShortcut.escapeJson(value.toString()) + "\""
    }

    private fun truncate(s: String, max: Int): String {
        val clean = s.replace('\n', ' ').replace('\r', ' ').trim { it <= ' ' }
        return if (clean.length <= max) clean else clean.substring(0, max) + "…"
    }
}
