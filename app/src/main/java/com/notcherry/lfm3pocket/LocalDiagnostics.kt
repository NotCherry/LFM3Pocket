package com.notcherry.lfm3pocket

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.function.LongSupplier

/**
 * On-device-only timing and stress breadcrumbs. Never opens sockets or uploads.
 * Operators can pull `diagnostics.ndjson` from app-private storage after ARM64 runs.
 */
class LocalDiagnostics(private val clock: LongSupplier) {
    enum class Kind {
        MODEL_LOAD,
        FIRST_TOKEN,
        TURN_COMPLETE,
        SPEECH,
        MEMORY,
        STRESS,
        DICTATION_MODEL,
        DICTATION_DIARIZE,
        DICTATION_TRANSCRIBE,
    }

    class Event(
        @JvmField val kind: Kind,
        @JvmField val atElapsedMs: Long,
        @JvmField val durationMs: Long,
        detail: String?,
    ) {
        @JvmField
        val detail: String = detail ?: ""
    }

    private val events = ArrayList<Event>()
    private val lock = Any()

    /** Explicit privacy contract for tests and release notes. */
    @Suppress("FunctionOnlyReturningConstant")
    fun uploadsTelemetry(): Boolean = false

    fun record(kind: Kind, durationMs: Long, detail: String?) {
        val at = clock.asLong
        synchronized(lock) {
            if (events.size >= MAX_EVENTS) {
                events.removeAt(0)
            }
            events.add(Event(kind, at, maxOf(0L, durationMs), detail))
        }
    }

    fun snapshot(): List<Event> =
        synchronized(lock) {
            Collections.unmodifiableList(ArrayList(events))
        }

    fun clear() {
        synchronized(lock) {
            events.clear()
        }
    }

    fun count(kind: Kind): Int =
        synchronized(lock) {
            events.count { it.kind == kind }
        }

    fun toNdjson(): String {
        val out = StringBuilder()
        for (event in snapshot()) {
            out.append(
                String.format(
                    Locale.US,
                    "{\"kind\":\"%s\",\"atElapsedMs\":%d,\"durationMs\":%d,\"detail\":%s}%n",
                    event.kind.name,
                    event.atElapsedMs,
                    event.durationMs,
                    jsonString(event.detail),
                ),
            )
        }
        return out.toString()
    }

    @Throws(IOException::class)
    fun writeTo(file: File) {
        val parent = file.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Could not create diagnostics directory")
        }
        OutputStreamWriter(FileOutputStream(file, false), StandardCharsets.UTF_8).use { writer ->
            writer.write(toNdjson())
        }
    }

    companion object {
        const val MAX_EVENTS = 500

        /**
         * Safely records a breadcrumb to [Lfm3PocketApplication.diagnostics] when running in the
         * Android app process. No-op under bare JVM/mock contexts.
         */
        @JvmStatic
        fun recordIfApp(context: Context?, kind: Kind, durationMs: Long, detail: String?) {
            val app = context?.applicationContext as? Lfm3PocketApplication ?: return
            app.diagnostics().record(kind, durationMs, detail)
        }

        /** Sanitizes dynamic detail values so paths/delimiters never leak or break key=value logs. */
        @JvmStatic
        fun sanitizeToken(raw: String?, maxLen: Int = 80): String {
            if (raw.isNullOrBlank()) return "none"
            val cleaned = raw
                .replace(Regex("(/[^\\s,;]+)+"), "<path>")
                .replace(Regex("[,=\\r\\n]+"), "_")
                .trim()
            return if (cleaned.length > maxLen) cleaned.substring(0, maxLen) else cleaned
        }

        private fun jsonString(value: String): String {
            val escaped = StringBuilder("\"")
            for (c in value) {
                when {
                    c == '\\' || c == '"' -> escaped.append('\\').append(c)
                    c == '\n' -> escaped.append("\\n")
                    c == '\r' -> escaped.append("\\r")
                    c.code < 0x20 -> escaped.append(String.format(Locale.US, "\\u%04x", c.code))
                    else -> escaped.append(c)
                }
            }
            return escaped.append('"').toString()
        }
    }
}
