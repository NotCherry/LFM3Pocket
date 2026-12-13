package com.notcherry.lfm3pocket.telemetry

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.os.StatFs
import com.notcherry.lfm3pocket.DeviceResourceMonitor
import com.notcherry.lfm3pocket.DiagnosticsReportBuilder
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * 100% offline, local-only diagnostic hub (ADR 0068).
 *
 * Persists soft-ANR traces, process-exit summaries, subsystem health escalations, and integrity
 * anomalies to a bounded local file ({@code files/telemetry-events.ndjson}) and includes them in
 * {@link #buildHealthCrashBundle}. Makes zero network calls.
 */
object LocalTelemetryHub {
    fun interface EventSink {
        fun onEvent(event: TelemetryEvent, urgent: Boolean)
    }

    private const val CRASH_DEDUPE_PREFS = "hanami_local_telemetry"
    private const val KEY_LAST_UNCAUGHT_CRASH_MS = "last_uncaught_crash_ms"
    internal const val CRASH_DEDUPE_WINDOW_MS = 15_000L
    internal const val LOCAL_EVENTS_FILE = "telemetry-events.ndjson"
    private const val MAX_LOCAL_EVENT_LINES = 40

    private val appRef = AtomicReference<Application?>()
    private val breadcrumbsRef = AtomicReference<BreadcrumbStore?>()
    private val watchdogRef = AtomicReference<SoftAnrWatchdog?>()
    private val eventSinkRef = AtomicReference<EventSink?>()
    private val localEventsLock = Any()

    val healthRegistry = FeatureHealthRegistry()
    val securityDetector = SecurityAnomalyDetector()

    @Volatile private var sessionId: String = generateSessionId()
    @Volatile private var activeModelExtension: String = ""
    @Volatile private var activeProjectorLoaded: Boolean = false
    @Volatile private var activeInferenceSummary: String = ""

    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "hanami-telemetry-io").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    @JvmStatic
    fun setEventSink(sink: EventSink?) {
        eventSinkRef.set(sink)
    }

    @JvmStatic
    fun init(application: Application) {
        try {
            if (!appRef.compareAndSet(null, application)) return
            val breadcrumbs = BreadcrumbStore(
                storageFile = File(application.filesDir, BreadcrumbStore.FILE_NAME),
                ioExecutor = ioExecutor,
            )
            breadcrumbsRef.set(breadcrumbs)
            breadcrumbs.record("APP", "STARTUP", "ver=${appVersion(application)}")
            healthRegistry.recordSuccess(SubsystemId.LOCAL_DIAGNOSTICS, 0L, "offline")

            val watchdog = SoftAnrWatchdog(
                onStallDetected = { stalledMs, stack -> recordSoftAnr(stalledMs, stack) },
            )
            watchdogRef.set(watchdog)
            watchdog.start()

            ioExecutor.execute {
                try {
                    val audit = securityDetector.runStartupIntegrityAudit(application)
                    breadcrumbs.record(
                        "SEC",
                        "STARTUP_AUDIT",
                        "installer=${audit.installerPackage} flags=${audit.flags.size}",
                    )
                    val highRisk = audit.flags.filter { SecurityAnomalyDetector.isHighRiskFlag(it) }
                    if (highRisk.isEmpty()) {
                        healthRegistry.recordSuccess(SubsystemId.INTEGRITY_AUDIT, 0L, audit.installerPackage)
                    } else {
                        healthRegistry.recordFailure(
                            SubsystemId.INTEGRITY_AUDIT,
                            highRisk.first(),
                            highRisk.joinToString(", "),
                            0L,
                            audit.installerPackage,
                        )
                        persistLocalEvent(
                            category = TelemetryCategory.SECURITY_ANOMALY,
                            severity = TelemetrySeverity.CRITICAL,
                            fingerprint = "startup_${highRisk.sorted().joinToString("_")}",
                            title = "Startup integrity anomaly (${highRisk.first()})",
                            summary = "Detected ${highRisk.size} high-risk integrity flag(s): ${highRisk.joinToString(", ")}",
                            extraMetrics = mapOf(
                                "installer" to audit.installerPackage,
                                "debuggable" to audit.isDebuggableBuild.toString(),
                            ),
                        )
                    }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    @JvmStatic
    fun onForegroundChanged(isForeground: Boolean) {
        try {
            watchdogRef.get()?.setForegrounded(isForeground)
            recordBreadcrumb("APP", if (isForeground) "FOREGROUND" else "BACKGROUND")
        } catch (_: Throwable) {}
    }

    @JvmStatic
    fun updateRuntimeContext(modelPath: String?, projectorLoaded: Boolean, inferenceSummary: String?) {
        try {
            activeModelExtension = TelemetryPrivacyGuard.safeExtensionOnly(modelPath)
            activeProjectorLoaded = projectorLoaded
            activeInferenceSummary = TelemetryPrivacyGuard.sanitizeShort(inferenceSummary, 240)
        } catch (_: Throwable) {}
    }

    @JvmStatic
    fun recordBreadcrumb(category: String, action: String, detail: String = "", durationMs: Long = 0L) {
        try {
            breadcrumbsRef.get()?.record(category, action, detail, durationMs)
        } catch (_: Throwable) {}
    }

    @JvmStatic
    fun recordHealthOk(subsystem: SubsystemId, latencyMs: Long = 0L, backend: String = "") {
        try {
            healthRegistry.recordSuccess(subsystem, latencyMs, backend)
            recordBreadcrumb("HEALTH", "${subsystem.wireName}_OK", backend, latencyMs)
        } catch (_: Throwable) {}
    }

    @JvmStatic
    fun recordHealthFail(
        subsystem: SubsystemId,
        errorCode: String,
        detail: String = "",
        latencyMs: Long = 0L,
        backend: String = "",
    ) {
        try {
            val sanitizedDetail = TelemetryPrivacyGuard.sanitizeShort(detail, 60)
            val (snap, escalated) = healthRegistry.recordFailure(subsystem, errorCode, detail, latencyMs, backend)
            recordBreadcrumb("HEALTH", "${subsystem.wireName}_FAIL", "$errorCode $sanitizedDetail", latencyMs)
            if (escalated) {
                ioExecutor.execute {
                    persistLocalEvent(
                        category = TelemetryCategory.RUNTIME_ERROR,
                        severity = TelemetrySeverity.ERROR,
                        fingerprint = "${subsystem.wireName}_${snap.lastErrorCode}",
                        title = "${subsystem.displayName} failed (${snap.lastErrorCode})",
                        summary = "${subsystem.displayName} transitioned to FAILED: ${snap.lastErrorDetail.ifEmpty { snap.lastErrorCode }}",
                        extraMetrics = mapOf(
                            "subsystem" to subsystem.wireName,
                            "backend" to snap.activeBackend,
                            "failCount" to snap.failCount.toString(),
                        ),
                    )
                }
            }
        } catch (_: Throwable) {}
    }

    @JvmStatic
    fun isSevereMemoryTrim(level: Int): Boolean {
        return level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
    }

    @JvmStatic
    fun recordTrimMemory(level: Int, usedHeapMb: Long) {
        try {
            recordBreadcrumb("MEM", "TRIM_$level", "usedHeapMb=$usedHeapMb")
            if (isSevereMemoryTrim(level)) {
                ioExecutor.execute {
                    persistLocalEvent(
                        category = TelemetryCategory.RUNTIME_ERROR,
                        severity = TelemetrySeverity.WARN,
                        fingerprint = "mem_trim_$level",
                        title = "Severe memory pressure (trim=$level)",
                        summary = "Android signaled severe memory pressure; JVM heap=${usedHeapMb}MB",
                        extraMetrics = mapOf("trimLevel" to level.toString(), "usedHeapMb" to usedHeapMb.toString()),
                    )
                }
            }
        } catch (_: Throwable) {}
    }

    @JvmStatic
    fun isDuplicateJavaCrashExit(reason: String, exitTimestampMs: Long, lastUncaughtCrashMs: Long): Boolean {
        if (reason != "CRASH" || lastUncaughtCrashMs <= 0L || exitTimestampMs <= 0L) return false
        return kotlin.math.abs(exitTimestampMs - lastUncaughtCrashMs) <= CRASH_DEDUPE_WINDOW_MS
    }

    /** Minimal crash-path work: record dedupe timestamp, flush breadcrumbs, and notify sink only if attached. */
    @JvmStatic
    fun recordUncaughtCrash(threadName: String?, error: Throwable?) {
        try {
            val app = appRef.get() ?: return
            val err = error ?: return
            val nowMs = System.currentTimeMillis()
            try {
                app.getSharedPreferences(CRASH_DEDUPE_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putLong(KEY_LAST_UNCAUGHT_CRASH_MS, nowMs)
                    .commit()
            } catch (_: Throwable) {}
            breadcrumbsRef.get()?.record("CRASH", err.javaClass.simpleName, "thread=${threadName ?: "?"}")
            breadcrumbsRef.get()?.flushSync()

            val sink = eventSinkRef.get() ?: return
            val topFrame = err.stackTrace.firstOrNull()?.let { "${it.className}.${it.methodName}:${it.lineNumber}" } ?: "unknown"
            val framesOnly = buildString {
                append(err.javaClass.name).append('\n')
                for (frame in err.stackTrace.take(40)) {
                    append("  at ").append(frame).append('\n')
                }
            }
            val event = buildEvent(
                app = app,
                category = TelemetryCategory.CRASH,
                severity = TelemetrySeverity.CRITICAL,
                fingerprint = "${err.javaClass.simpleName}_$topFrame",
                title = "Uncaught ${err.javaClass.simpleName} on ${threadName ?: "?"}",
                summary = "Uncaught ${err.javaClass.name} at $topFrame",
                stackOrTrace = framesOnly,
                extraMetrics = mapOf("thread" to (threadName ?: "?"), "topFrame" to topFrame),
            )
            sink.onEvent(event, true)
        } catch (_: Throwable) {}
    }

    @JvmStatic
    fun recordProcessExit(
        reason: String,
        status: Int,
        importance: Int,
        exitTimestampMs: Long,
        description: String?,
        trace: String?,
    ) {
        try {
            val app = appRef.get() ?: return
            val isInteresting = reason in setOf(
                "CRASH_NATIVE", "CRASH", "ANR", "LOW_MEMORY", "SIGNALED", "EXCESSIVE_RESOURCE", "INIT_FAILURE",
            )
            if (!isInteresting) return
            val lastUncaught = try {
                app.getSharedPreferences(CRASH_DEDUPE_PREFS, Context.MODE_PRIVATE)
                    .getLong(KEY_LAST_UNCAUGHT_CRASH_MS, 0L)
            } catch (_: Throwable) {
                0L
            }
            if (isDuplicateJavaCrashExit(reason, exitTimestampMs, lastUncaught)) {
                recordBreadcrumb("EXIT", "SKIP_DUP_JAVA_CRASH", "ts=$exitTimestampMs")
                return
            }
            ioExecutor.execute {
                val sev = if (reason == "CRASH_NATIVE" || reason == "ANR" || reason == "SIGNALED") {
                    TelemetrySeverity.CRITICAL
                } else {
                    TelemetrySeverity.ERROR
                }
                persistLocalEvent(
                    category = TelemetryCategory.NATIVE_EXIT,
                    severity = sev,
                    fingerprint = "exit_${reason}_$status",
                    title = "Previous process exit: $reason (status=$status)",
                    summary = TelemetryPrivacyGuard.sanitizeShort(description?.ifBlank { reason } ?: reason, 260),
                    stackOrTrace = trace ?: "",
                    extraMetrics = mapOf(
                        "reason" to reason,
                        "status" to status.toString(),
                        "importance" to importance.toString(),
                    ),
                )
            }
        } catch (_: Throwable) {}
    }

    @JvmStatic
    @JvmOverloads
    fun recordSecurityAnomaly(
        source: String,
        reasonCode: String,
        metricDetail: String = "",
        escalationThreshold: Int = 1,
    ) {
        try {
            val sanitizedMetric = TelemetryPrivacyGuard.sanitizeShort(metricDetail, 120)
            val (count, escalated) = securityDetector.recordAbuseSignal(source, reasonCode, escalationThreshold)
            recordBreadcrumb("SEC", "${source}_$reasonCode", "count=$count $sanitizedMetric")
            if (escalated) {
                ioExecutor.execute {
                    persistLocalEvent(
                        category = TelemetryCategory.SECURITY_ANOMALY,
                        severity = TelemetrySeverity.CRITICAL,
                        fingerprint = "abuse_${source}_$reasonCode",
                        title = "Security anomaly: $source / $reasonCode",
                        summary = "Observed anomalous action in $source ($reasonCode, count=$count). $sanitizedMetric",
                        extraMetrics = mapOf(
                            "source" to source,
                            "reason" to reasonCode,
                            "count" to count.toString(),
                        ),
                    )
                }
            }
        } catch (_: Throwable) {}
    }

    private fun recordSoftAnr(stalledMs: Long, mainStack: String) {
        try {
            recordBreadcrumb("WATCHDOG", "SOFT_ANR", "stalledMs=$stalledMs", stalledMs)
            ioExecutor.execute {
                val topFrame = mainStack.lineSequence().drop(1).firstOrNull()?.trim()?.take(64) ?: "main"
                persistLocalEvent(
                    category = TelemetryCategory.SOFT_ANR,
                    severity = TelemetrySeverity.ERROR,
                    fingerprint = "soft_anr_$topFrame",
                    title = "Main thread stalled for ${stalledMs}ms",
                    summary = "Foreground UI thread missed heartbeat for ${stalledMs}ms.",
                    stackOrTrace = mainStack,
                    extraMetrics = mapOf("stalledMs" to stalledMs.toString()),
                )
            }
        } catch (_: Throwable) {}
    }

    /** Builds a redacted offline Health & Crash Bundle including local soft-ANR/exit/security events. */
    @JvmStatic
    fun buildHealthCrashBundle(
        context: Context,
        deviceInfoOverride: DiagnosticsReportBuilder.DeviceInfo? = null,
        crashLogTail: String = "",
    ): String {
        val app = appRef.get() ?: context.applicationContext as? Application ?: return "Diagnostics unavailable."
        val localEvents = readLocalEventsTail(app)
        val combinedTrace = buildString {
            if (localEvents.isNotBlank()) {
                append("=== Local Recorded Diagnostic Events (soft-ANR / exits / alerts) ===\n")
                append(localEvents)
                if (crashLogTail.isNotBlank()) append("\n\n")
            }
            if (crashLogTail.isNotBlank()) {
                append("=== Crash Log ===\n")
                append(crashLogTail)
            }
        }
        val event = buildEvent(
            app = app,
            category = TelemetryCategory.HEALTH_SNAPSHOT,
            severity = TelemetrySeverity.INFO,
            fingerprint = "health_crash_bundle",
            title = "Health & Crash Bundle",
            summary = "Redacted technical diagnostics · ${healthRegistry.summaryLine()}",
            stackOrTrace = combinedTrace,
            deviceInfoOverride = deviceInfoOverride,
        )
        return TelemetryPrivacyGuard.sanitizeText(event.toMarkdownReport())
    }

    @JvmStatic
    fun clearAllLocalDiagnostics() {
        try {
            breadcrumbsRef.get()?.clear()
            healthRegistry.clear()
            securityDetector.clear()
            sessionId = generateSessionId()
            val app = appRef.get()
            if (app != null) {
                synchronized(localEventsLock) {
                    File(app.filesDir, LOCAL_EVENTS_FILE).delete()
                }
            }
        } catch (_: Throwable) {}
    }

    internal fun appendLocalEventLine(file: File, event: TelemetryEvent) {
        synchronized(localEventsLock) {
            try {
                val parent = file.parentFile
                if (parent != null && !parent.exists()) parent.mkdirs()
                val existing = if (file.isFile) {
                    file.readLines(StandardCharsets.UTF_8).filter { it.isNotBlank() }
                } else {
                    emptyList()
                }
                val updated = (existing + event.toJson().toString()).takeLast(MAX_LOCAL_EVENT_LINES)
                file.writeText(updated.joinToString("\n") + "\n", StandardCharsets.UTF_8)
            } catch (_: Throwable) {}
        }
    }

    fun buildSnapshotEvent(
        context: Context,
        category: TelemetryCategory = TelemetryCategory.HEALTH_SNAPSHOT,
        severity: TelemetrySeverity = TelemetrySeverity.INFO,
        title: String = "Diagnostic Snapshot",
        summary: String = healthRegistry.summaryLine(),
        deviceInfoOverride: DiagnosticsReportBuilder.DeviceInfo? = null,
        crashLogTail: String = "",
        extraMetrics: Map<String, String> = emptyMap(),
    ): TelemetryEvent? {
        val app = appRef.get() ?: context.applicationContext as? Application ?: return null
        return buildEvent(
            app = app,
            category = category,
            severity = severity,
            fingerprint = "${category.wireName}_${System.currentTimeMillis()}",
            title = title,
            summary = summary,
            stackOrTrace = if (crashLogTail.length > 5_500) "…(truncated)\n" + crashLogTail.takeLast(5_500) else crashLogTail,
            extraMetrics = extraMetrics,
            deviceInfoOverride = deviceInfoOverride,
        )
    }

    private fun persistLocalEvent(
        category: TelemetryCategory,
        severity: TelemetrySeverity,
        fingerprint: String,
        title: String,
        summary: String,
        stackOrTrace: String = "",
        extraMetrics: Map<String, String> = emptyMap(),
    ) {
        val app = appRef.get() ?: return
        val event = buildEvent(app, category, severity, fingerprint, title, summary, stackOrTrace, extraMetrics)
        appendLocalEventLine(File(app.filesDir, LOCAL_EVENTS_FILE), event)
        val urgent = severity == TelemetrySeverity.CRITICAL ||
            category == TelemetryCategory.NATIVE_EXIT ||
            category == TelemetryCategory.SECURITY_ANOMALY
        eventSinkRef.get()?.onEvent(event, urgent)
    }

    private fun readLocalEventsTail(app: Application): String = synchronized(localEventsLock) {
        try {
            val file = File(app.filesDir, LOCAL_EVENTS_FILE)
            if (!file.isFile) return ""
            file.readLines(StandardCharsets.UTF_8).takeLast(12).joinToString("\n")
        } catch (_: Throwable) {
            ""
        }
    }

    private fun buildEvent(
        app: Application,
        category: TelemetryCategory,
        severity: TelemetrySeverity,
        fingerprint: String,
        title: String,
        summary: String,
        stackOrTrace: String = "",
        extraMetrics: Map<String, String> = emptyMap(),
        deviceInfoOverride: DiagnosticsReportBuilder.DeviceInfo? = null,
    ): TelemetryEvent {
        val res = deviceInfoOverride?.resources ?: DeviceResourceMonitor.sample(app)
        val modelKind = deviceInfoOverride?.modelBasename?.takeIf { it.isNotBlank() }
            ?.let { TelemetryPrivacyGuard.safeExtensionOnly(it) }
            ?: activeModelExtension
        val device = DeviceTelemetrySnapshot(
            appVersion = deviceInfoOverride?.appVersion?.ifBlank { appVersion(app) } ?: appVersion(app),
            sessionId = sessionId,
            deviceModel = deviceInfoOverride?.deviceModel?.ifBlank { "${Build.MANUFACTURER} ${Build.MODEL}".trim() }
                ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            androidSdk = Build.VERSION.SDK_INT,
            androidRelease = Build.VERSION.RELEASE ?: "",
            abis = Build.SUPPORTED_ABIS?.joinToString(", ") ?: "",
            totalRamMb = res.totalRamMb,
            availRamMb = res.availRamMb,
            appRssMb = res.appRssMb,
            lowMemory = res.lowMemory,
            thermalState = res.thermalState,
            freeStorageMb = freeStorageMb(app),
            modelExtension = modelKind,
            projectorLoaded = deviceInfoOverride?.projectorLoaded ?: activeProjectorLoaded,
            inferenceSummary = deviceInfoOverride?.inferenceSummary?.ifBlank { activeInferenceSummary } ?: activeInferenceSummary,
        )
        return TelemetryEvent(
            id = UUID.randomUUID().toString().replace("-", "").take(12),
            timestampMs = System.currentTimeMillis(),
            category = category,
            severity = severity,
            fingerprint = fingerprint,
            title = title,
            summary = summary,
            device = device,
            healthMatrix = healthRegistry.snapshotAll(),
            securityFlags = securityDetector.currentFlags(),
            breadcrumbs = breadcrumbsRef.get()?.snapshot(40) ?: emptyList(),
            stackOrTrace = stackOrTrace,
            extraMetrics = extraMetrics,
        )
    }

    private fun appVersion(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0)?.versionName ?: "unknown"
    } catch (_: Throwable) {
        "unknown"
    }

    private fun freeStorageMb(context: Context): Long = try {
        StatFs(context.filesDir.absolutePath).availableBytes / (1024L * 1024L)
    } catch (_: Throwable) {
        0L
    }

    private fun generateSessionId(): String {
        val bytes = ByteArray(6)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
