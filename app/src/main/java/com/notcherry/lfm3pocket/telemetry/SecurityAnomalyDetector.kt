package com.notcherry.lfm3pocket.telemetry

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Observe-and-alert integrity & runtime abuse detector (ADR 0068).
 *
 * - Never bricks rooted or developer phones.
 * - Streams {@code /proc/self/maps} in a bounded loop (up to 512 KB / 4,000 lines) because procfs
 *   seq_file reads return ~1 page per single {@code read()} call.
 * - Uses {@code signingCertificateHistory.lastOrNull()} so APK v3 key rotation checks the newest cert.
 * - Thresholds noisy runtime signals so normal LLM tool mistakes never cause false-positive alerts.
 */
class SecurityAnomalyDetector(
    private val expectedReleaseSigningSha256: String = "",
) {
    data class IntegrityAuditResult(
        val signingSha256: String,
        val installerPackage: String,
        val isDebuggableBuild: Boolean,
        val flags: List<String>,
    )

    private val lock = Any()
    private val activeFlags = LinkedHashSet<String>()
    private val abuseCounters = ConcurrentHashMap<String, AtomicInteger>()

    @Volatile private var lastAudit: IntegrityAuditResult? = null

    fun runStartupIntegrityAudit(context: Context): IntegrityAuditResult {
        val flags = LinkedHashSet<String>()
        val isDebuggable = try {
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        } catch (_: Throwable) {
            false
        }
        val signingSha = readSigningCertSha256(context)
        val installer = readInstallerPackage(context)

        if (!isDebuggable && expectedReleaseSigningSha256.isNotBlank() &&
            signingSha.isNotBlank() && !signingSha.equals(expectedReleaseSigningSha256, ignoreCase = true)
        ) {
            flags.add("APK_SIGNATURE_MISMATCH")
        }
        if (isDebuggable) {
            flags.add("BUILD_DEBUGGABLE")
        }
        if (installer == "unknown" || installer == "sideload") {
            flags.add("INSTALL_SOURCE_${installer.uppercase(Locale.US)}")
        }

        val debuggerAttached = try {
            Debug.isDebuggerConnected() || Debug.waitingForDebugger()
        } catch (_: Throwable) {
            false
        }
        if (debuggerAttached && !isDebuggable) {
            flags.add("DEBUGGER_ATTACHED_RELEASE")
        }

        val tracerPid = readTracerPid("/proc/self/status")
        if (tracerPid > 0 && !isDebuggable) {
            flags.add("TRACER_PID_NONZERO")
        }

        val mapIndicators = scanProcMapsFile(File("/proc/self/maps"))
        mapIndicators.forEach { flags.add("HOOK_INDICATOR_$it") }

        val result = IntegrityAuditResult(
            signingSha256 = signingSha,
            installerPackage = installer,
            isDebuggableBuild = isDebuggable,
            flags = flags.toList(),
        )
        lastAudit = result
        synchronized(lock) { activeFlags.addAll(flags) }
        return result
    }

    /**
     * Increments the counter for {@code (source, reasonCode)}. Only adds a high-risk
     * {@code ABUSE_*} flag once {@code count >= escalationThreshold}. Returns {@code (count, escalated)}.
     */
    fun recordAbuseSignal(
        source: String,
        reasonCode: String,
        escalationThreshold: Int = 1,
    ): Pair<Int, Boolean> {
        val cleanSource = TelemetryPrivacyGuard.sanitizeShort(source, 32).uppercase(Locale.US)
        val cleanReason = TelemetryPrivacyGuard.sanitizeShort(reasonCode, 48).uppercase(Locale.US)
        val key = "${cleanSource}_${cleanReason}"
        val count = abuseCounters.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
        val threshold = maxOf(1, escalationThreshold)
        val escalated = count == threshold
        if (count >= threshold) {
            synchronized(lock) { activeFlags.add("ABUSE_$key") }
        }
        return count to escalated
    }

    fun currentFlags(): List<String> = synchronized(lock) { activeFlags.toList() }

    fun hasHighRiskFlags(): Boolean = synchronized(lock) { activeFlags.any { isHighRiskFlag(it) } }

    fun lastAudit(): IntegrityAuditResult? = lastAudit

    fun clear() {
        synchronized(lock) { activeFlags.clear() }
        abuseCounters.clear()
        lastAudit = null
    }

    companion object {
        private const val MAX_PROC_MAPS_BYTES = 512 * 1024
        private const val MAX_PROC_MAPS_LINES = 4_000
        private val HOOK_MARKERS = listOf(
            "frida" to "FRIDA",
            "xposed" to "XPOSED",
            "lsposed" to "LSPOSED",
            "substrate" to "SUBSTRATE",
            "libgadget" to "FRIDA_GADGET",
        )

        @JvmStatic
        fun isHighRiskFlag(flag: String): Boolean {
            return flag == "APK_SIGNATURE_MISMATCH" ||
                flag == "DEBUGGER_ATTACHED_RELEASE" ||
                flag == "TRACER_PID_NONZERO" ||
                flag.startsWith("HOOK_INDICATOR_") ||
                flag.startsWith("ABUSE_")
        }

        /** Streams an InputStream line-by-line up to bounded limits so procfs seq_file reads never truncate. */
        @JvmStatic
        fun scanProcMapsStream(
            input: InputStream,
            maxBytes: Int = MAX_PROC_MAPS_BYTES,
            maxLines: Int = MAX_PROC_MAPS_LINES,
        ): List<String> {
            val found = LinkedHashSet<String>()
            var bytesRead = 0
            var linesRead = 0
            BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { reader ->
                while (linesRead < maxLines && bytesRead < maxBytes) {
                    val line = reader.readLine() ?: break
                    linesRead++
                    bytesRead += line.length + 1
                    val lower = line.lowercase(Locale.ROOT)
                    for ((needle, tag) in HOOK_MARKERS) {
                        if (lower.contains(needle)) {
                            found.add(tag)
                        }
                    }
                }
            }
            return found.toList()
        }

        @JvmStatic
        fun scanProcMapsForHooks(mapsContent: String?): List<String> {
            if (mapsContent.isNullOrBlank()) return emptyList()
            return scanProcMapsStream(mapsContent.byteInputStream(StandardCharsets.UTF_8))
        }

        @JvmStatic
        fun parseTracerPid(procStatusContent: String?): Int {
            if (procStatusContent.isNullOrBlank()) return 0
            for (line in procStatusContent.lineSequence()) {
                if (line.startsWith("TracerPid:")) {
                    return line.substringAfter(':').trim().toIntOrNull() ?: 0
                }
            }
            return 0
        }

        private fun scanProcMapsFile(file: File): List<String> = try {
            if (!file.canRead()) emptyList()
            else FileInputStream(file).use { scanProcMapsStream(it) }
        } catch (_: Throwable) {
            emptyList()
        }

        private fun readTracerPid(path: String): Int = try {
            val file = File(path)
            if (!file.canRead()) 0
            else FileInputStream(file).use { input ->
                val sb = StringBuilder()
                BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { reader ->
                    var lines = 0
                    while (lines < 80) {
                        val line = reader.readLine() ?: break
                        sb.append(line).append('\n')
                        lines++
                    }
                }
                parseTracerPid(sb.toString())
            }
        } catch (_: Throwable) {
            0
        }

        @Suppress("DEPRECATION")
        private fun readSigningCertSha256(context: Context): String = try {
            val pm = context.packageManager
            val certBytes: ByteArray? = if (Build.VERSION.SDK_INT >= 28) {
                val pi = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val info = pi.signingInfo
                val sigs = if (info == null) null
                else if (info.hasMultipleSigners()) info.apkContentsSigners
                else info.signingCertificateHistory
                // signingCertificateHistory is ordered oldest -> newest (APK v3 rotation).
                sigs?.lastOrNull()?.toByteArray()
            } else {
                val pi = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                pi.signatures?.lastOrNull()?.toByteArray()
            }
            if (certBytes == null) ""
            else MessageDigest.getInstance("SHA-256").digest(certBytes).joinToString("") { "%02x".format(it) }
        } catch (_: Throwable) {
            ""
        }

        @Suppress("DEPRECATION")
        private fun readInstallerPackage(context: Context): String = try {
            val pm = context.packageManager
            val pkg = if (Build.VERSION.SDK_INT >= 30) {
                pm.getInstallSourceInfo(context.packageName).installingPackageName
            } else {
                pm.getInstallerPackageName(context.packageName)
            }
            when {
                pkg.isNullOrBlank() -> "sideload"
                pkg == "com.android.vending" -> "play_store"
                pkg == "org.fdroid.fdroid" -> "fdroid"
                pkg == "com.android.shell" -> "adb"
                else -> TelemetryPrivacyGuard.sanitizeShort(pkg, 48)
            }
        } catch (_: Throwable) {
            "unknown"
        }
    }
}
