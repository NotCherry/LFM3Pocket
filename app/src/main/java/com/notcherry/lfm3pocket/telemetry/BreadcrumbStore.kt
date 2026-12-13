package com.notcherry.lfm3pocket.telemetry

import java.io.File
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.concurrent.Executor

/**
 * Bounded 100-entry structured breadcrumb ring buffer persisted asynchronously to
 * {@code files/telemetry-breadcrumbs.ndjson} off the inference and main threads (ADR 0068).
 *
 * When {@code ioExecutor} is supplied, initial disk load runs asynchronously off the main thread
 * and prepends historical entries ahead of any breadcrumbs recorded during cold start.
 */
class BreadcrumbStore(
    private val storageFile: File?,
    private val ioExecutor: Executor? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val maxEntries: Int = MAX_ENTRIES,
) {
    private val lock = Any()
    private val entries = ArrayDeque<BreadcrumbEntry>(maxEntries)
    @Volatile private var flushScheduled = false
    @Volatile private var clearedBeforeLoad = false

    init {
        if (storageFile != null) {
            if (ioExecutor != null) {
                try {
                    ioExecutor.execute { loadFromDiskAndMerge() }
                } catch (_: Throwable) {}
            } else {
                loadFromDiskAndMerge()
            }
        }
    }

    fun record(category: String, action: String, detail: String = "", durationMs: Long = 0L) {
        val entry = BreadcrumbEntry(
            timestampMs = clockMs(),
            category = TelemetryPrivacyGuard.sanitizeShort(category, 32),
            action = TelemetryPrivacyGuard.sanitizeShort(action, 48),
            detail = TelemetryPrivacyGuard.sanitizeShort(detail, 180),
            durationMs = maxOf(0L, durationMs),
        )
        synchronized(lock) {
            while (entries.size >= maxEntries) {
                entries.removeFirst()
            }
            entries.addLast(entry)
        }
        scheduleFlush()
    }

    fun snapshot(limit: Int = maxEntries): List<BreadcrumbEntry> = synchronized(lock) {
        val all = entries.toList()
        if (all.size <= limit) all else all.subList(all.size - limit, all.size)
    }

    fun flushSync() {
        val file = storageFile ?: return
        val lines = synchronized(lock) { entries.map { it.toJson().toString() } }
        try {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(lines.joinToString("\n") + if (lines.isEmpty()) "" else "\n", StandardCharsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText(StandardCharsets.UTF_8), StandardCharsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Throwable) {}
    }

    fun clear() {
        synchronized(lock) {
            clearedBeforeLoad = true
            entries.clear()
        }
        try {
            storageFile?.delete()
        } catch (_: Throwable) {}
    }

    private fun loadFromDiskAndMerge() {
        val file = storageFile ?: return
        if (!file.isFile) return
        try {
            val parsed = file.readLines(StandardCharsets.UTF_8)
                .asSequence()
                .filter { it.isNotBlank() }
                .mapNotNull { BreadcrumbEntry.fromJsonLine(it) }
                .toList()
            synchronized(lock) {
                if (clearedBeforeLoad) return
                val merged = ArrayList<BreadcrumbEntry>(parsed.size + entries.size)
                merged.addAll(parsed)
                merged.addAll(entries)
                val tail = if (merged.size <= maxEntries) merged else merged.subList(merged.size - maxEntries, merged.size)
                entries.clear()
                entries.addAll(tail)
            }
        } catch (_: Throwable) {}
    }

    private fun scheduleFlush() {
        if (storageFile == null) return
        val exec = ioExecutor
        if (exec == null) {
            flushSync()
            return
        }
        if (flushScheduled) return
        flushScheduled = true
        try {
            exec.execute {
                flushScheduled = false
                flushSync()
            }
        } catch (_: Throwable) {
            flushScheduled = false
        }
    }

    companion object {
        const val FILE_NAME = "telemetry-breadcrumbs.ndjson"
        const val MAX_ENTRIES = 100
    }
}
