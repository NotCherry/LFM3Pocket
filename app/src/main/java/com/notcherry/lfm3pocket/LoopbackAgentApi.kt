package com.notcherry.lfm3pocket

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import java.util.regex.Pattern
import org.json.JSONException
import org.json.JSONObject

/**
 * Opt-in HTTP listener bound exclusively to 127.0.0.1. It can submit a prompt,
 * but can never approve a tool or create USER_ACTION authority.
 */
class LoopbackAgentApi(
    prompts: PromptHandler?,
    log: Consumer<String>?,
    tokenSupplier: TokenSupplier?,
    port: Int,
) {
    fun interface PromptHandler {
        /** @return false when the runtime refused the turn */
        fun submit(prompt: String): Boolean
    }

    fun interface TokenSupplier {
        fun token(): String?
    }

    private val enabled = AtomicBoolean(false)
    private val prompts: PromptHandler? = prompts
    private val log: Consumer<String> = log ?: Consumer { }
    private val tokenSupplier: TokenSupplier = tokenSupplier ?: TokenSupplier { "" }
    private val requestedPort: Int = port
    private val acceptors = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(1),
    )
    private val clients = ThreadPoolExecutor(
        2,
        4,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(8),
        { runnable ->
            val thread = Thread(runnable, "loopback-api-client")
            thread.isDaemon = true
            thread
        },
        ThreadPoolExecutor.AbortPolicy(),
    )

    @Volatile
    private var server: ServerSocket? = null

    @Volatile
    private var boundPort: Int = port

    constructor(prompts: PromptHandler?, log: Consumer<String>?) :
        this(prompts, log, TokenSupplier { "" }, DEFAULT_PORT)

    constructor(
        prompts: PromptHandler?,
        log: Consumer<String>?,
        tokenSupplier: TokenSupplier?,
    ) : this(prompts, log, tokenSupplier, DEFAULT_PORT)

    @Synchronized
    fun isRunning(): Boolean {
        val socket = server
        return socket != null && !socket.isClosed
    }

    fun port(): Int = boundPort

    @Synchronized
    fun setEnabled(on: Boolean) {
        enabled.set(on)
        if (on) start() else stop()
    }

    @Synchronized
    fun start() {
        if (!enabled.get() || isRunning()) return
        try {
            val socket = ServerSocket(requestedPort, 8, InetAddress.getByName("127.0.0.1"))
            server = socket
            boundPort = socket.localPort
            acceptors.execute { acceptLoop(socket) }
            log.accept("Loopback API listening on 127.0.0.1:" + boundPort)
        } catch (error: IOException) {
            server = null
            boundPort = requestedPort
            log.accept("Loopback API failed to bind: " + error.message)
        } catch (error: RejectedExecutionException) {
            server = null
            boundPort = requestedPort
            log.accept("Loopback API failed to bind: " + error.message)
        }
    }

    @Synchronized
    fun stop() {
        val socket = server
        server = null
        if (socket != null) {
            try {
                socket.close()
            } catch (ignored: IOException) {
                // Mechanical conversion; preserves Java ignored close failure.
            }
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            try {
                val client = socket.accept()
                if (!client.inetAddress.isLoopbackAddress) {
                    client.close()
                    continue
                }
                try {
                    clients.execute { serve(client) }
                } catch (overloaded: RejectedExecutionException) {
                    writeErrorAndClose(client, 503, "Server busy")
                }
            } catch (closed: IOException) {
                return
            }
        }
    }

    private fun serve(socket: Socket) {
        try {
            socket.use { client ->
                client.soTimeout = SOCKET_TIMEOUT_MS
                val input: InputStream = client.getInputStream()
                val out: OutputStream = client.getOutputStream()
                val expected = tokenSupplier.token()
                val request = readRequest(input, expected)
                val response: String = if (request == null) {
                    text(400, "Malformed or oversized request")
                } else if (!request.authorized) {
                    text(401, "Unauthorized")
                } else {
                    handle(request.method, request.path, request.body, prompts)
                }
                out.write(response.toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }
        } catch (ignored: IOException) {
            // A malformed, timed-out, or disconnected local client must not affect the accept loop.
        }
    }

    internal class Request(
        @JvmField val method: String,
        @JvmField val path: String,
        @JvmField val body: String,
        @JvmField val authorized: Boolean,
    ) {
        constructor(method: String, path: String, body: String) :
            this(method, path, body, false)
    }

    companion object {
        const val DEFAULT_PORT = 17834
        internal const val MAX_HEADER_BYTES = 8 * 1024
        internal const val MAX_BODY_BYTES = 16 * 1024
        private const val SOCKET_TIMEOUT_MS = 3000

        /** Pure routing used by tests and by the bounded socket handler for authorized requests. */
        // @JvmName keeps the exact JVM name: internal members are otherwise
        // name-mangled, which would break the Java test callers.
        @JvmStatic
        @JvmName("handle")
        internal fun handle(
            method: String?,
            path: String?,
            body: String?,
            prompts: PromptHandler?,
        ): String {
            val verb = method?.uppercase(Locale.ROOT) ?: ""
            val route = path ?: ""
            if ("POST" == verb && "/v1/approve" == route) {
                return text(403, "Loopback cannot approve Android actions.")
            }
            if ("POST" == verb && "/v1/ask" == route) {
                val prompt = extractPrompt(body)
                if (prompt == null || prompt.all { Character.isWhitespace(it) }) {
                    return text(400, "Missing or invalid prompt")
                }
                val accepted = prompts != null && prompts.submit(prompt)
                return if (accepted) text(202, "Accepted") else text(409, "Runtime refused the turn")
            }
            if ("GET" == verb && "/health" == route) return text(200, "ok")
            return text(404, "Not found")
        }

        @JvmStatic
        @JvmName("readRequest")
        @Throws(IOException::class)
        internal fun readRequest(input: InputStream): Request? = readRequest(input, "")

        @JvmStatic
        @JvmName("readRequest")
        @Throws(IOException::class)
        @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
        internal fun readRequest(input: InputStream, expectedToken: String?): Request? {
            val header = ByteArrayOutputStream()
            var matched = 0
            while (header.size() < MAX_HEADER_BYTES) {
                val value = input.read()
                if (value < 0) return null
                header.write(value)
                if ((matched == 0 && value == '\r'.code) ||
                    (matched == 1 && value == '\n'.code) ||
                    (matched == 2 && value == '\r'.code) ||
                    (matched == 3 && value == '\n'.code)
                ) {
                    matched++
                    if (matched == 4) break
                } else {
                    matched = if (value == '\r'.code) 1 else 0
                }
            }
            if (matched != 4) return null
            val lines = Pattern.compile("\\r\\n")
                .split(String(header.toByteArray(), StandardCharsets.ISO_8859_1), -1)
            if (lines.isEmpty() || lines[0].isEmpty()) return null
            val requestLine = Pattern.compile(" ").split(lines[0], -1)
            if (requestLine.size != 3 ||
                !("HTTP/1.1" == requestLine[2] || "HTTP/1.0" == requestLine[2]) ||
                requestLine[0].isEmpty() || !requestLine[1].startsWith("/") ||
                requestLine[1].contains("#") || requestLine[1].indexOf('\\') >= 0
            ) {
                return null
            }

            var contentLength = 0
            var seenLength = false
            var authorized = false
            val required = expectedToken ?: ""
            for (i in 1 until lines.size) {
                val line = lines[i]
                if (line.isEmpty()) break
                if (line[0] == ' ' || line[0] == '\t') return null
                val colon = line.indexOf(':')
                if (colon <= 0) return null
                val name = line.substring(0, colon).trim { it <= ' ' }.lowercase(Locale.ROOT)
                val value = line.substring(colon + 1).trim { it <= ' ' }
                if ("transfer-encoding" == name) return null
                if ("content-length" == name) {
                    if (seenLength || value.isEmpty()) return null
                    seenLength = true
                    try {
                        contentLength = Integer.parseInt(value)
                    } catch (invalid: NumberFormatException) {
                        return null
                    }
                    if (contentLength < 0 || contentLength > MAX_BODY_BYTES) return null
                } else if ("authorization" == name) {
                    authorized = required.isNotEmpty() && ("Bearer " + required) == value
                }
            }
            val bodyBytes = ByteArray(contentLength)
            var offset = 0
            while (offset < bodyBytes.size) {
                val count = input.read(bodyBytes, offset, bodyBytes.size - offset)
                if (count < 0) return null
                offset += count
            }
            return Request(
                requestLine[0],
                requestLine[1],
                String(bodyBytes, StandardCharsets.UTF_8),
                authorized,
            )
        }

        private fun writeErrorAndClose(socket: Socket, status: Int, message: String) {
            try {
                socket.use { client ->
                    client.getOutputStream().use { out ->
                        client.soTimeout = SOCKET_TIMEOUT_MS
                        out.write(text(status, message).toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    }
                }
            } catch (ignored: IOException) {
                // Mechanical conversion; preserves Java ignored close/write failure.
            }
        }

        private fun extractPrompt(body: String?): String? {
            if (body == null) return null
            val trimmed = body.trim { it <= ' ' }
            if (trimmed.startsWith("{")) {
                try {
                    val json = JSONObject(trimmed)
                    val value = json.opt("prompt")
                    return value as? String
                } catch (invalid: JSONException) {
                    return null
                }
            }
            return trimmed
        }

        private fun text(code: Int, message: String): String {
            val reason = when (code) {
                200 -> "OK"
                202 -> "Accepted"
                400 -> "Bad Request"
                401 -> "Unauthorized"
                403 -> "Forbidden"
                409 -> "Conflict"
                503 -> "Service Unavailable"
                else -> "Not Found"
            }
            val bytes = message.toByteArray(StandardCharsets.UTF_8)
            return "HTTP/1.1 " + code + " " + reason +
                "\r\nContent-Type: text/plain; charset=utf-8\r\n" +
                "Content-Length: " + bytes.size + "\r\nConnection: close\r\n\r\n" + message
        }
    }
}
