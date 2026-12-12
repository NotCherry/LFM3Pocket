package com.notcherry.lfm3pocket.telemetry

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Observe-and-alert integrity & malicious-action detector (ADR 0067).
 *
 * Policy:
 * - Never bricks rooted or developer phones.
 * - Reports tampering/hooking/repackaging flags and runtime abuse attempts (path traversal,
 *   corrupt/oversized imports, unauthorized LAN viewer token bursts, exported-intent probing)
 *   as high-priority {@link TelemetryCategory#SECURITY_ANOMALY} alerts.
 */
class SecurityAnomalyDetector(
    private val expectedReleaseSigningSha256: String = TelemetryBuildConfig.EXPECTED_RELEASE_SIGNING_SHA256,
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

        val mapIndicators = scanProcMapsForHooks(readFileBounded("/proc/self/maps", 256_000))
        mapIndicators.forEach { flags.add("HOOK_INDICATOR_$it") }

        val result = IntegrityAuditResult(
            signingSha256 = signingSha,
            installerPackage = installer,
            isDebuggableBuild = isDebuggable,
            flags = flags.toList(),
        )
        lastAudit = result
        synchronized(lock) {
            activeFlags.addAll(flags)
        }
        return result
    }

    /**
     * Records a runtime malicious/abusive action attempt (e.g. path traversal, oversized/corrupt
     * import, unauthorized LAN token brute-force, malformed exported intent).
     * Returns the updated count for that (source, reasonCode) pair.
     */
    fun recordAbuseSignal(source: String, reasonCode: String): Int {
        val cleanSource = TelemetryPrivacyGuard.sanitizeShort(source, 32).uppercase(Locale.US)
        val cleanReason = TelemetryPrivacyGuard.sanitizeShort(reasonCode, 48).uppercase(Locale.US)
        val key = "${cleanSource}_${cleanReason}"
        val count = abuseCounters.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
        synchronized(lock) {
            activeFlags.add("ABUSE_$key")
        }
        return count
    }

    fun currentFlags(): List<String> = synchronized(lock) {
        activeFlags.toList()
    }

    fun hasHighRiskFlags(): Boolean = synchronized(lock) {
        activeFlags.any { isHighRiskFlag(it) }
    }

    fun lastAudit(): IntegrityAuditResult? = lastAudit

    fun clear() {
        synchronized(lock) { activeFlags.clear() }
        abuseCounters.clear()
        lastAudit = null
    }

    companion object {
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

        /** Pure parser exposed for JVM unit tests. */
        @JvmStatic
        fun scanProcMapsForHooks(mapsContent: String?): List<String> {
            if (mapsContent.isNullOrBlank()) return emptyList()
            val lower = mapsContent.lowercase(Locale.ROOT)
            val found = LinkedHashSet<String>()
            for ((needle, tag) in HOOK_MARKERS) {
                if (lower.contains(needle)) {
                    found.add(tag)
                }
            }
            return found.toList()
        }

        /** Pure parser exposed for JVM unit tests. */
        @JvmStatic
        fun parseTracerPid(procStatusContent: String?): Int {
            if (procStatusContent.isNullOrBlank()) return 0
            for (line in procStatusContent.lineSequence()) {
                if (line.startsWith("TracerPid:")) {
                    val value = line.substringAfter(':').trim()
                    return value.toIntOrNull() ?: 0
                }
            }
            return 0
        }

        private fun readTracerPid(path: String): Int = parseTracerPid(readFileBounded(path, 16_000))

        private fun readFileBounded(path: String, maxBytes: Int): String {
            return try {
                val file = File(path)
                if (!file.canRead()) return ""
                file.inputStream().use { input ->
                    val buf = ByteArray(maxBytes)
                    val n = input.read(buf)
                    if (n <= 0) "" else String(buf, 0, n, Charsets.UTF_8)
                }
            } catch (_: Throwable) {
                ""
            }
        }

        @Suppress("DEPRECATION")
        private fun readSigningCertSha256(context: Context): String {
            return try {
                val pm = context.packageManager
                val certBytes: ByteArray? = if (Build.VERSION.SDK_INT >= 28) {
                    val pi = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                    val info = pi.signingInfo
                    val sigs = if (info == null) null else if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
                    sigs?.firstOrNull()?.toByteArray()
                } else {
                    val pi = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                    pi.signatures?.firstOrNull()?.toByteArray()
                }
                if (certBytes == null) return ""
                val digest = MessageDigest.getInstance("SHA-256").digest(certBytes)
                digest.joinToString("") { "%02x".format(it) }
            } catch (_: Throwable) {
                ""
            }
        }

        @Suppress("DEPRECATION")
        private fun readInstallerPackage(context: Context): String {
            return try {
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
}
