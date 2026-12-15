package com.notcherry.lfm3pocket

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.notcherry.lfm3pocket.telemetry.LocalTelemetryHub
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Local-only crash evidence: last uncaught Java exception plus Android 11+
 * [ApplicationExitInfo] reasons. Never uploads.
 */
object CrashLog {
    internal const val FILE_NAME = "crash-log.txt"
    private const val PREFS_NAME = "hanami_crash_log"
    private const val KEY_LAST_EXIT_TS = "last_exit_timestamp"
    private const val MAX_CHARS = 48_000
    private val LOCK = Any()

    internal class ExitEntry(
        @JvmField val reason: String?,
        @JvmField val status: Int,
        @JvmField val importance: Int,
        @JvmField val timestamp: Long,
        @JvmField val description: String?,
        @JvmField val trace: String?,
    )

    /** Install process-wide. Safe to call more than once. */
    @JvmStatic
    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                recordUncaught(app, thread, error)
                LocalTelemetryHub.recordUncaughtCrash(
                    if (thread == null) "?" else thread.name,
                    error,
                )
            } catch (ignored: Throwable) {
                // Crash logging must never replace the original failure.
            }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                System.err.println(error)
                System.exit(10)
            }
        }
    }

    /** Append only unseen process-exit reasons (API 30+). No-op on older devices or when unchanged. */
    @JvmStatic
    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    fun captureExitInfo(context: Context?) {
        if (context == null || Build.VERSION.SDK_INT < 30) return
        try {
            val am = context.getSystemService(ActivityManager::class.java)
            if (am == null) return
            val exits = am.getHistoricalProcessExitReasons(null, 0, 8)
            if (exits == null || exits.isEmpty()) return
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            var lastTs = prefs.getLong(KEY_LAST_EXIT_TS, 0L)
            if (lastTs == 0L) {
                lastTs = maxLoggedExitTimestamp(read(context))
            }
            val unseen = ArrayList<ExitEntry>()
            for (info in exits) {
                if (info.timestamp <= lastTs) continue
                var trace: String? = null
                val traceStream = if (Build.VERSION.SDK_INT >= 31) info.traceInputStream else null
                if (traceStream != null) {
                    trace = readLimited(traceStream, 8_000)
                }
                unseen.add(
                    ExitEntry(
                        reasonLabel(info.reason),
                        info.status,
                        info.importance,
                        info.timestamp,
                        nullToEmpty(info.description),
                        trace,
                    ),
                )
            }
            val updatedTs = recordNewExits(file(context), lastTs, unseen)
            if (updatedTs > prefs.getLong(KEY_LAST_EXIT_TS, 0L)) {
                prefs.edit().putLong(KEY_LAST_EXIT_TS, updatedTs).apply()
                for (entry in unseen) {
                    LocalTelemetryHub.recordProcessExit(
                        entry.reason ?: "",
                        entry.status,
                        entry.importance,
                        entry.timestamp,
                        entry.description,
                        entry.trace,
                    )
                }
            }
        } catch (ignored: Throwable) {
            // Exit-info collection is best-effort.
        }
    }

    /**
     * Test seam: append only exit entries newer than [lastRecordedTimestamp] and return
     * the updated high-water timestamp. Returns [lastRecordedTimestamp] without writing
     * when no new entries exist.
     */
    // @JvmName keeps the exact JVM name: internal members are otherwise
    // name-mangled, which would break the Java test callers.
    @JvmStatic
    @JvmName("recordNewExits")
    internal fun recordNewExits(
        target: File?,
        lastRecordedTimestamp: Long,
        exits: @JvmSuppressWildcards List<ExitEntry?>?,
    ): Long {
        if (exits == null || exits.isEmpty()) return lastRecordedTimestamp
        var maxTs = lastRecordedTimestamp
        val block = StringBuilder()
        var count = 0
        for (info in exits) {
            if (info == null || info.timestamp <= lastRecordedTimestamp) continue
            if (count == 0) {
                block.append("--- process exits @ ").append(isoNow()).append(" ---\n")
            }
            count++
            if (info.timestamp > maxTs) maxTs = info.timestamp
            block.append("reason=").append(nullToEmpty(info.reason))
                .append(" status=").append(info.status)
                .append(" importance=").append(info.importance)
                .append(" timestamp=").append(info.timestamp)
                .append(" description=").append(nullToEmpty(info.description))
                .append('\n')
            if (AndroidPermissionGate.isAndroid17MemoryLimiterExit(info.description)) {
                block.append(
                    "note=Android 17 MemoryLimiter terminated the app; " +
                        "try a smaller quantization or lower context length.\n",
                )
            }
            val trace = info.trace
            if (trace != null && !trace.all { Character.isWhitespace(it) }) {
                block.append("trace:\n").append(trace).append('\n')
            }
        }
        if (count > 0) {
            appendFile(target, block.toString())
        }
        return maxTs
    }

    /** Parse the largest recorded `timestamp=` value from an existing crash log. */
    @JvmStatic
    @JvmName("maxLoggedExitTimestamp")
    internal fun maxLoggedExitTimestamp(logText: String?): Long {
        if (logText == null || logText.isEmpty()) return 0L
        var maxTs = 0L
        val needle = "timestamp="
        var idx = 0
        while (true) {
            idx = logText.indexOf(needle, idx)
            if (idx < 0) break
            val start = idx + needle.length
            var end = start
            while (end < logText.length && Character.isDigit(logText[end])) {
                end++
            }
            if (end > start) {
                try {
                    val ts = java.lang.Long.parseLong(logText.substring(start, end))
                    if (ts > maxTs) maxTs = ts
                } catch (ignored: NumberFormatException) {
                    // Mechanical conversion; preserves Java ignored parse failure.
                }
            }
            idx = end
        }
        return maxTs
    }

    @JvmStatic
    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    @JvmStatic
    fun read(context: Context): String = readFile(file(context))

    @JvmStatic
    fun clear(context: Context) {
        clearFile(file(context))
    }

    @JvmStatic
    @JvmName("recordUncaught")
    internal fun recordUncaught(context: Context, thread: Thread?, error: Throwable) {
        recordUncaught(file(context), thread, error)
    }

    /** Test seam: write an uncaught block into an arbitrary crash-log file. */
    @JvmStatic
    @JvmName("recordUncaught")
    internal fun recordUncaught(target: File?, thread: Thread?, error: Throwable) {
        val stack = StringWriter()
        error.printStackTrace(PrintWriter(stack))
        val block = "--- uncaught @ " + isoNow() + " ---\n" +
            "thread=" + (if (thread == null) "?" else thread.name) + "\n" +
            stack + "\n"
        appendFile(target, block)
    }

    @JvmStatic
    @JvmName("readFile")
    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    internal fun readFile(target: File?): String {
        if (target == null || !target.isFile) return ""
        return try {
            readLimited(FileInputStream(target), MAX_CHARS)
        } catch (e: Exception) {
            ""
        }
    }

    @JvmStatic
    @JvmName("clearFile")
    internal fun clearFile(target: File?) {
        synchronized(LOCK) {
            target?.delete()
        }
    }

    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    private fun appendFile(target: File?, block: String) {
        synchronized(LOCK) {
            try {
                if (target == null) return
                val parent = target.parentFile
                if (parent != null && !parent.exists() && !parent.mkdirs()) return
                val existing = if (target.isFile) {
                    readLimited(FileInputStream(target), MAX_CHARS)
                } else {
                    ""
                }
                var merged = block + existing
                if (merged.length > MAX_CHARS) merged = merged.substring(0, MAX_CHARS)
                OutputStreamWriter(
                    FileOutputStream(target, false),
                    StandardCharsets.UTF_8,
                ).use { writer ->
                    writer.write(merged)
                }
            } catch (ignored: Exception) {
                // Mechanical conversion; preserves Java ignored write failure.
            }
        }
    }

    private fun readLimited(input: InputStream, maxChars: Int): String {
        val out = StringBuilder()
        BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { reader ->
            val buf = CharArray(2048)
            while (out.length < maxChars) {
                val n = reader.read(buf)
                if (n < 0) break
                val take = minOf(n, maxChars - out.length)
                out.append(buf, 0, take)
            }
        }
        return out.toString()
    }

    private fun isoNow(): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date())
    }

    private fun nullToEmpty(value: String?): String = value ?: ""

    private fun reasonLabel(reason: Int): String {
        if (Build.VERSION.SDK_INT < 30) return reason.toString()
        return when (reason) {
            ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
            ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
            ApplicationExitInfo.REASON_CRASH -> "CRASH"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
            ApplicationExitInfo.REASON_ANR -> "ANR"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
            ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
            ApplicationExitInfo.REASON_OTHER -> "OTHER"
            ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
            else -> "REASON_" + reason
        }
    }
}
