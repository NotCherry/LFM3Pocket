package com.notcherry.lfm3pocket.telemetry

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Write-only HTTPS JSON publisher for Hanami's opt-in telemetry relay (ADR 0069).
 *
 * - Strictly HTTPS-only (rejects cleartext HTTP and public unauthenticated ntfy.sh).
 * - Distinguishes permanent 4xx client errors (poison payloads) from transient 429/5xx/I/O errors
 *   so {@link TelemetryOutbox} never suffers head-of-line blocking.
 */
object RelayPublisher {
    const val MAX_PAYLOAD_BYTES = 60_000
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val MAX_RESPONSE_BYTES = 2_048

    data class PublishRequest(
        val endpointUrl: String,
        val body: ByteArray,
    )

    data class PublishResult(
        val statusCode: Int,
        val responseSnippet: String,
    )

    class HttpPublishException(
        val statusCode: Int,
        val retryAfterSeconds: Long = 0L,
        message: String,
    ) : IOException(message) {
        /** Permanent 3xx (redirects disabled) or 4xx (excluding 408/429) should not retry forever. */
        val isPermanentClientError: Boolean
            get() = (statusCode in 300..399) || (statusCode in 400..499 && statusCode != 408 && statusCode != 429)
    }

    fun interface Transport {
        @Throws(IOException::class)
        fun postJson(request: PublishRequest): PublishResult
    }

    @JvmField
    val HTTP_TRANSPORT: Transport = Transport { req ->
        val validUrl = TelemetryConfigStore.normalizeRelayUrl(req.endpointUrl)
            ?: throw HttpPublishException(400, 0L, "Relay requires a valid HTTPS endpoint URL")
        val conn = (URL(validUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", "Hanami/1.0 (Android; OptInTelemetry)")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        try {
            conn.outputStream.use { out -> out.write(req.body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = readBounded(stream, MAX_RESPONSE_BYTES).trim()
            if (code !in 200..299) {
                val retryAfter = conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull() ?: 0L
                throw HttpPublishException(
                    statusCode = code,
                    retryAfterSeconds = maxOf(0L, retryAfter),
                    message = "Relay HTTP $code${if (body.isEmpty()) "" else ": $body"}",
                )
            }
            PublishResult(code, body)
        } finally {
            conn.disconnect()
        }
    }

    @Throws(IOException::class)
    fun publish(
        relayUrl: String,
        event: TelemetryEvent,
        transport: Transport = HTTP_TRANSPORT,
    ): PublishResult {
        val validUrl = TelemetryConfigStore.normalizeRelayUrl(relayUrl)
            ?: throw HttpPublishException(400, 0L, "Invalid or non-HTTPS relay URL")
        // All string fields are already redacted inside TelemetryEvent.toJson().
        val jsonPayload = event.toJson().toString()
        val bytes = jsonPayload.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > MAX_PAYLOAD_BYTES) {
            throw HttpPublishException(413, 0L, "Telemetry payload exceeds ${MAX_PAYLOAD_BYTES}B cap")
        }
        return transport.postJson(PublishRequest(validUrl, bytes))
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
