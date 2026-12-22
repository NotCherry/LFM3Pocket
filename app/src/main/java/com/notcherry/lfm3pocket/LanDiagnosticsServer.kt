package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.telemetry.LocalTelemetryHub
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Enumeration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

/**
 * Opt-in, read-only local Wi-Fi HTTP diagnostics viewer so developers/users can inspect live
 * sanitized processing traces and crash logs from a PC browser on the same LAN without ADB.
 *
 * Off by default; protected by a fresh per-session random URL token; serves read-only GET
 * endpoints only (`/` HTML auto-refresh view, `/raw` plain Markdown, `/ndjson`).
 */
class LanDiagnosticsServer(
    reportMarkdownSupplier: Supplier<@JvmSuppressWildcards String?>?,
    ndjsonSupplier: Supplier<@JvmSuppressWildcards String?>?,
    requestedPort: Int,
) {
    private val reportMarkdownSupplier: Supplier<String?>
    private val ndjsonSupplier: Supplier<String?>
    private val requestedPort: Int
    private val executor: ExecutorService = Executors.newCachedThreadPool { r ->
        val t = Thread(r, "hanami-lan-diag")
        t.isDaemon = true
        t
    }

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var sessionToken: String = ""

    @Volatile
    private var boundPort: Int = 0

    private val invalidTokenAttempts = AtomicInteger(0)

    init {
        if (reportMarkdownSupplier == null) {
            throw IllegalArgumentException("Missing report supplier")
        }
        this.reportMarkdownSupplier = reportMarkdownSupplier
        this.ndjsonSupplier = ndjsonSupplier ?: Supplier { "" }
        this.requestedPort = maxOf(0, requestedPort)
    }

    constructor(
        reportMarkdownSupplier: Supplier<@JvmSuppressWildcards String?>?,
        ndjsonSupplier: Supplier<@JvmSuppressWildcards String?>?,
    ) : this(reportMarkdownSupplier, ndjsonSupplier, 0)

    @Synchronized
    fun isRunning(): Boolean {
        val socket = serverSocket
        return socket != null && !socket.isClosed
    }

    fun port(): Int = boundPort

    fun token(): String = sessionToken

    /** Starts listening on all local interfaces with a fresh random token and returns the LAN URL. */
    @Synchronized
    @Throws(IOException::class)
    fun start(): String {
        if (isRunning()) return displayUrl()
        val bytes = ByteArray(12)
        SecureRandom().nextBytes(bytes)
        sessionToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val socket = ServerSocket(requestedPort)
        serverSocket = socket
        boundPort = socket.localPort
        executor.execute { acceptLoop(socket) }
        return displayUrl()
    }

    @Synchronized
    fun stop() {
        val socket = serverSocket
        serverSocket = null
        boundPort = 0
        sessionToken = ""
        if (socket != null) {
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
        executor.shutdownNow()
    }

    fun displayUrl(): String {
        if (!isRunning()) return ""
        val host = findLocalLanIpv4()
        return "http://" + host + ":" + boundPort + "/?token=" + sessionToken
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            try {
                val client = socket.accept()
                executor.execute { handleClient(client) }
            } catch (_: IOException) {
                break
            }
        }
    }

    private fun handleClient(client: Socket) {
        try {
            client.use { s ->
                s.soTimeout = 4000
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                val requestLine: String? = reader.readLine()
                if (requestLine == null || requestLine.isEmpty()) return
                // Java String.split drops trailing empty strings; Kotlin split keeps them,
                // which would change parts.size for e.g. "GET ". Keep the Java semantics.
                val parts = (requestLine as java.lang.String).split(" ")
                if (parts.size < 2) return
                val method = parts[0]
                val target = parts[1]
                // Drain headers up to 32 lines
                for (i in 0 until 32) {
                    val line: String? = reader.readLine()
                    if (line == null || line.isEmpty()) break
                }
                if (!"GET".equals(method, ignoreCase = true)) {
                    writeResponse(
                        s.getOutputStream(), 405, "text/plain; charset=utf-8",
                        "Method Not Allowed (read-only GET only)\n",
                    )
                    return
                }
                var path = target
                var query = ""
                val qIdx = target.indexOf('?')
                if (qIdx >= 0) {
                    path = target.substring(0, qIdx)
                    query = target.substring(qIdx + 1)
                }
                val provided = extractQueryParam(query, "token")
                if (!constantTimeEquals(sessionToken, provided)) {
                    val fails = invalidTokenAttempts.incrementAndGet()
                    if (fails == 5 || (fails > 5 && fails % 20 == 0)) {
                        LocalTelemetryHub.recordSecurityAnomaly(
                            "LAN_VIEWER", "AUTH_BRUTE_FORCE", "invalidTokens=" + fails, 1,
                        )
                    }
                    writeResponse(
                        s.getOutputStream(), 403, "text/plain; charset=utf-8",
                        "Forbidden: missing or invalid token\n",
                    )
                    return
                }
                if ("/raw" == path) {
                    val md = DiagnosticsReportBuilder.redactSecrets(reportMarkdownSupplier.get())
                    writeResponse(s.getOutputStream(), 200, "text/plain; charset=utf-8", md)
                } else if ("/ndjson" == path) {
                    val nd = DiagnosticsReportBuilder.redactSecrets(ndjsonSupplier.get())
                    writeResponse(s.getOutputStream(), 200, "application/x-ndjson; charset=utf-8", nd)
                } else {
                    val md = DiagnosticsReportBuilder.redactSecrets(reportMarkdownSupplier.get())
                    val html = "<!doctype html><html><head><meta charset='utf-8'>" +
                        "<meta http-equiv='refresh' content='5'>" +
                        "<title>Hanami Local Diagnostics</title>" +
                        "<style>body{background:#121316;color:#ece7df;font-family:monospace;" +
                        "padding:20px;line-height:1.45;}" +
                        "a{color:#e0a96d;}pre{white-space:pre-wrap;background:#1c1e24;padding:16px;" +
                        "border-radius:8px;border:1px solid #2d3039;}</style>" +
                        "</head><body><h2>Hanami On-Device Diagnostics (auto-refresh 5s)</h2>" +
                        "<p><a href='/raw?token=" + sessionToken + "'>Raw Markdown</a> · " +
                        "<a href='/ndjson?token=" + sessionToken + "'>NDJSON Events</a></p>" +
                        "<pre>" + escapeHtml(md) + "</pre></body></html>"
                    writeResponse(s.getOutputStream(), 200, "text/html; charset=utf-8", html)
                }
            }
        } catch (_: Throwable) {
        }
    }

    companion object {
        @Throws(IOException::class)
        private fun writeResponse(out: OutputStream, status: Int, contentType: String, body: String?) {
            val payload = (body ?: "").toByteArray(StandardCharsets.UTF_8)
            val reason = if (status == 200) "OK" else if (status == 403) "Forbidden" else "Method Not Allowed"
            val headers = "HTTP/1.1 " + status + " " + reason + "\r\n" +
                "Content-Type: " + contentType + "\r\n" +
                "Cache-Control: no-store\r\n" +
                "Content-Length: " + payload.size + "\r\n" +
                "Connection: close\r\n\r\n"
            out.write(headers.toByteArray(StandardCharsets.US_ASCII))
            out.write(payload)
            out.flush()
        }

        private fun extractQueryParam(query: String?, key: String): String {
            if (query == null || query.isEmpty()) return ""
            for (pair in (query as java.lang.String).split("&")) {
                val eq = pair.indexOf('=')
                if (eq > 0 && key == pair.substring(0, eq)) {
                    return pair.substring(eq + 1)
                }
            }
            return ""
        }

        private fun constantTimeEquals(a: String?, b: String?): Boolean {
            if (a == null || b == null || a.isEmpty()) return false
            return MessageDigest.isEqual(
                a.toByteArray(StandardCharsets.UTF_8),
                b.toByteArray(StandardCharsets.UTF_8),
            )
        }

        private fun escapeHtml(s: String): String {
            return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        }

        @JvmStatic
        internal fun findLocalLanIpv4(): String {
            try {
                val ifaces: Enumeration<NetworkInterface>? = NetworkInterface.getNetworkInterfaces()
                while (ifaces != null && ifaces.hasMoreElements()) {
                    val nif = ifaces.nextElement()
                    if (!nif.isUp || nif.isLoopback) continue
                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr: InetAddress = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            return addr.hostAddress
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            return "127.0.0.1"
        }
    }
}
