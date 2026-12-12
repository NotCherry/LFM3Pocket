package com.notcherry.lfm3pocket.telemetry

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure {@code HttpURLConnection} publisher pinned strictly to {@code https://ntfy.sh/<topic>}
 * (ADR 0067). Zero external HTTP dependencies; injectable {@link Transport} seam for JVM tests.
 *
 * Delivery strategy:
 * - Short reports (<= 3,800 bytes UTF-8) are sent as HTTPS POST Markdown messages so they render
 *   inline in ntfy apps and {@code scripts/ntfy-pull.py}.
 * - Detailed reports (> 3,800 bytes) are sent as HTTPS PUT file attachments
 *   ({@code Filename: hanami-<category>-<ts>.md}) with a compact header summary so nothing is lost.
 */
object NtfyPublisher {
    const val NTFY_BASE_URL = "https://ntfy.sh/"
    const val INLINE_MAX_BYTES = 3_800
    const val ATTACHMENT_MAX_BYTES = 128_000
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val MAX_RESPONSE_BYTES = 2_048

    data class PublishRequest(
        val method: String,
        val endpointUrl: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    data class PublishResult(
        val statusCode: Int,
        val responseSnippet: String,
    ) {
        val isSuccess: Boolean get() = statusCode in 200..299
    }

    fun interface Transport {
        @Throws(IOException::class)
        fun send(request: PublishRequest): PublishResult
    }

    @JvmField
    val HTTP_TRANSPORT: Transport = Transport { req ->
        validateEndpoint(req.endpointUrl)
        val conn = (URL(req.endpointUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = req.method
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", "Hanami/1.0 (Android; Telemetry)")
            req.headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            conn.outputStream.use { out -> out.write(req.body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = readBounded(stream, MAX_RESPONSE_BYTES).trim()
            if (code !in 200..299) {
                throw IOException("ntfy HTTP $code${if (body.isEmpty()) "" else ": $body"}")
            }
            PublishResult(code, body)
        } finally {
            conn.disconnect()
        }
    }

    @Throws(IOException::class)
    fun publish(
        topic: String,
        event: TelemetryEvent,
        transport: Transport = HTTP_TRANSPORT,
    ): PublishResult {
        val cleanTopic = TelemetryConfigStore.normalizeTopicInput(topic)
            ?: throw IOException("Invalid ntfy.sh topic")
        val endpoint = NTFY_BASE_URL + cleanTopic
        validateEndpoint(endpoint)

        val markdown = TelemetryPrivacyGuard.sanitizeText(event.toMarkdownReport())
        val rawBytes = markdown.toByteArray(StandardCharsets.UTF_8)
        val headerTitle = sanitizeHeaderValue(
            "[Hanami ${event.category.wireName.uppercase(Locale.US)}] ${event.title}",
            120,
        )

        val request = if (rawBytes.size <= INLINE_MAX_BYTES) {
            PublishRequest(
                method = "POST",
                endpointUrl = endpoint,
                headers = linkedMapOf(
                    "Title" to headerTitle,
                    "Priority" to event.severity.ntfyPriority.toString(),
                    "Tags" to event.category.defaultTags,
                    "Markdown" to "yes",
                    "Content-Type" to "text/markdown; charset=utf-8",
                ),
                body = rawBytes,
            )
        } else {
            val bounded = if (rawBytes.size <= ATTACHMENT_MAX_BYTES) {
                rawBytes
            } else {
                rawBytes.copyOf(ATTACHMENT_MAX_BYTES)
            }
            val filename = "hanami-${event.category.wireName}-${event.timestampMs}.md"
            val shortSummary = sanitizeHeaderValue(
                "${event.summary} (${event.device.appVersion} · ${event.device.deviceModel} · install=${event.device.installIdHash})",
                220,
            )
            PublishRequest(
                method = "PUT",
                endpointUrl = endpoint,
                headers = linkedMapOf(
                    "Title" to headerTitle,
                    "Message" to shortSummary,
                    "Priority" to event.severity.ntfyPriority.toString(),
                    "Tags" to event.category.defaultTags,
                    "Filename" to filename,
                    "Content-Type" to "text/markdown; charset=utf-8",
                ),
                body = bounded,
            )
        }
        return transport.send(request)
    }

    @Throws(IOException::class)
    internal fun validateEndpoint(url: String) {
        if (!url.startsWith(NTFY_BASE_URL)) {
            throw IOException("Telemetry publisher is pinned strictly to https://ntfy.sh/<topic>")
        }
        val topicPart = url.substring(NTFY_BASE_URL.length)
        if (!TelemetryConfigStore.isValidTopic(topicPart)) {
            throw IOException("Invalid ntfy.sh topic segment")
        }
    }

    private fun sanitizeHeaderValue(raw: String, maxChars: Int): String {
        val cleaned = TelemetryPrivacyGuard.sanitizeShort(raw, maxChars)
            .replace("\r", " ")
            .replace("\n", " ")
        // HTTP headers must be ISO-8859-1 / ASCII-safe for HttpURLConnection reliability.
        val sb = StringBuilder(cleaned.length)
        for (c in cleaned) {
            sb.append(if (c.code in 0x20..0x7e) c else ' ')
        }
        return sb.toString().trim().ifEmpty { "Hanami Telemetry" }
    }

    private fun readBounded(stream: InputStream?, maxBytes: Int): String {
        if (stream == null) return ""
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        var total = 0
        var n: Int
        while (stream.read(buf).also { n = it } != -1 && total < maxBytes) {
            val take = minOf(n, maxBytes - total)
            out.write(buf, 0, take)
            total += take
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }
}
