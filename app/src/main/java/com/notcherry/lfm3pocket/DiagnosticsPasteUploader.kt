package com.notcherry.lfm3pocket

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Explicit user-triggered, zero-cost paste upload for sanitized diagnostic logs.
 *
 * Privacy contract: never called in the background; invoked only after the user explicitly taps
 * "Upload sanitized log & open GitHub Issue" and confirms the redaction preview dialog.
 * Strictly HTTPS-only; tries `dpaste.org` (7-day auto-expiry) with fallback to `paste.rs`.
 */
object DiagnosticsPasteUploader {
    const val DPASTE_ENDPOINT = "https://dpaste.org/api/"
    const val PASTE_RS_ENDPOINT = "https://paste.rs/"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val MAX_UPLOAD_CHARS = 48_000
    private const val MAX_RESPONSE_BYTES = 4_096

    fun interface Transport {
        @Throws(IOException::class)
        fun post(url: String?, contentType: String, body: ByteArray): String
    }

    @JvmField
    val HTTP_TRANSPORT: Transport = Transport { endpoint, contentType, body ->
        if (endpoint == null || !endpoint.lowercase(Locale.ROOT).startsWith("https://")) {
            throw IOException("Paste upload requires HTTPS.")
        }
        val conn = URL(endpoint).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.setRequestProperty("Content-Type", contentType)
        conn.setRequestProperty("User-Agent", "Hanami/1.0 (Android; Diagnostics)")
        try {
            conn.outputStream.use { out -> out.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200 until 300) conn.inputStream else conn.errorStream
            val response = readBounded(stream, MAX_RESPONSE_BYTES).trim { it <= ' ' }
            if (code < 200 || code >= 300) {
                throw IOException("HTTP " + code + if (response.isEmpty()) "" else ": " + response)
            }
            response
        } finally {
            conn.disconnect()
        }
    }

    /** Uploads sanitized text via default HTTPS paste services and returns the resulting HTTPS URL. */
    @JvmStatic
    @Throws(IOException::class)
    fun upload(rawReport: String?): String = upload(rawReport, HTTP_TRANSPORT)

    @JvmStatic
    @Throws(IOException::class)
    fun upload(rawReport: String?, transport: Transport?): String {
        if (transport == null) throw IOException("Missing HTTP transport")
        var sanitized = DiagnosticsReportBuilder.redactSecrets(rawReport ?: "")
            .trim { it <= ' ' }
        if (sanitized.isEmpty()) throw IOException("Diagnostics report is empty.")
        if (sanitized.length > MAX_UPLOAD_CHARS) {
            sanitized = sanitized.substring(0, MAX_UPLOAD_CHARS) + "\n…(truncated)"
        }

        var firstError: IOException = IOException("dpaste.org returned unexpected response.")
        try {
            val form = "content=" + URLEncoder.encode(sanitized, StandardCharsets.UTF_8.name()) +
                "&syntax=text&expiry_days=7"
            val url = parseReturnedUrl(
                transport.post(
                    DPASTE_ENDPOINT,
                    "application/x-www-form-urlencoded; charset=utf-8",
                    form.toByteArray(StandardCharsets.UTF_8),
                ),
            )
            if (url != null) return url
            firstError = IOException("dpaste.org returned unexpected response.")
        } catch (e: IOException) {
            firstError = e
        }

        try {
            val url = parseReturnedUrl(
                transport.post(
                    PASTE_RS_ENDPOINT,
                    "text/plain; charset=utf-8",
                    sanitized.toByteArray(StandardCharsets.UTF_8),
                ),
            )
            if (url != null) return url
            throw IOException("paste.rs returned unexpected response.")
        } catch (secondError: IOException) {
            throw IOException(
                "Upload failed (dpaste: " + firstError.message +
                    "; paste.rs: " + secondError.message + ")",
            )
        }
    }

    @JvmStatic
    fun parseReturnedUrl(response: String?): String? {
        if (response == null) return null
        var trimmed = response.trim { it <= ' ' }
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length > 2) {
            trimmed = trimmed.substring(1, trimmed.length - 1).trim { it <= ' ' }
        }
        val nl = trimmed.indexOf('\n')
        if (nl > 0) trimmed = trimmed.substring(0, nl).trim { it <= ' ' }
        if (trimmed.startsWith("https://") && trimmed.length < 256 && !trimmed.contains(" ")) {
            return trimmed
        }
        return null
    }

    @Throws(IOException::class)
    private fun readBounded(input: InputStream?, maxBytes: Int): String {
        if (input == null) return ""
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n == -1) break
            val take = minOf(n, maxBytes - total)
            if (take > 0) {
                out.write(buf, 0, take)
                total += take
            }
            if (total >= maxBytes) break
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }
}
