package com.notcherry.lfm3pocket

import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Collections
import java.util.Date
import java.util.Deque
import java.util.Locale
import java.util.TimeZone

/**
 * Bounded in-memory ring buffer of sanitized on-device processing phases (PDF extraction,
 * multimodal projector, prompt prefill chunks, decode tok/s, RAM/thermal snapshots).
 *
 * Privacy invariant: never stores user prompt text, document content, or API secrets.
 */
class ProcessingTelemetry {
    class Entry(
        @JvmField val timestampMs: Long,
        stage: String?,
        durationMs: Long,
        detail: String?,
    ) {
        @JvmField
        val stage: String = stage ?: "INFO"

        @JvmField
        val durationMs: Long = maxOf(0L, durationMs)

        @JvmField
        val detail: String = detail ?: ""

        fun formatLine(): String {
            val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
            fmt.timeZone = TimeZone.getDefault()
            val sb = StringBuilder()
            sb.append(fmt.format(Date(timestampMs)))
                .append(" [").append(stage).append("]")
            if (durationMs > 0L) {
                sb.append(" ").append(durationMs).append("ms")
            }
            if (detail.isNotEmpty()) {
                sb.append(" · ").append(detail)
            }
            return sb.toString()
        }
    }

    private val entries: Deque<Entry> = ArrayDeque(MAX_ENTRIES)

    @Volatile
    private var lastLiveSummaryValue: String = ""

    @Synchronized
    fun record(stage: String?, durationMs: Long, detail: String?) {
        val entry = Entry(System.currentTimeMillis(), stage, durationMs, detail)
        if (entries.size >= MAX_ENTRIES) {
            entries.removeFirst()
        }
        entries.addLast(entry)
        lastLiveSummaryValue = entry.formatLine()
    }

    @Synchronized
    fun snapshot(): List<Entry> =
        Collections.unmodifiableList(ArrayList(entries))

    @Synchronized
    fun recentLines(limit: Int): List<String> {
        val cap = maxOf(1, limit)
        val all = ArrayList(entries)
        val start = maxOf(0, all.size - cap)
        val out = ArrayList<String>(all.size - start)
        for (i in start until all.size) {
            out.add(all[i].formatLine())
        }
        return out
    }

    fun lastLiveSummary(): String = lastLiveSummaryValue

    @Synchronized
    fun clear() {
        entries.clear()
        lastLiveSummaryValue = ""
    }

    companion object {
        private const val MAX_ENTRIES = 60
    }
}
