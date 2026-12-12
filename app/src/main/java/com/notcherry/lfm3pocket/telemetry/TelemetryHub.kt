package com.notcherry.lfm3pocket.telemetry

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.StatFs
import com.notcherry.lfm3pocket.CpuTopology
import com.notcherry.lfm3pocket.DeviceResourceMonitor
import com.notcherry.lfm3pocket.DiagnosticsReportBuilder
import com.notcherry.lfm3pocket.NativeBridge
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Process-wide telemetry & security monitoring facade (ADR 0067).
 *
 * Design invariants:
 * - Never executes on {@code runtime.worker()} ({@code hanami-infer}); owns a dedicated
 *   low-priority daemon executor ({@code hanami-telemetry-io}).
 * - Every public entrypoint catches {@code Throwable} so OOM or transient I/O errors can
 *   never crash or deadlock the host app.
 * - Safe to call in JVM unit tests when uninitialized (no-op unless installed).
 */
object TelemetryHub {
    private val appRef = AtomicReference<Application?>()
    private val configRef = AtomicReference<TelemetryConfigStore?>()
    private val outboxRef = AtomicReference<TelemetryOutbox?>()
    private val breadcrumbsRef = AtomicReference<BreadcrumbStore?>()
    private val watchdogRef = AtomicReference<SoftAnrWatchdog?>()

    val healthRegistry = FeatureHealthRegistry()
    val securityDetector = SecurityAnomalyDetector()

    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "hanami-telemetry-io").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    @Volatile private var activeModelBasename: String = ""
    @Volatile private var activeProjectorLoaded: Boolean = false
    @Volatile private var activeInferenceSummary: String = ""

    @JvmStatic
    fun init(application: Application) {
        try {
            if (!appRef.compareAndSet(null, application)) return
            val config = TelemetryConfigStore(application)
            val outbox = TelemetryOutbox(File(application.filesDir, TelemetryOutbox.DIR_NAME))
            val breadcrumbs = BreadcrumbStore(
                storageFile = File(application.filesDir, BreadcrumbStore.FILE_NAME),
                ioExecutor = ioExecutor,
            )
            configRef.set(config)
            outboxRef.set(outbox)
            breadcrumbsRef.set(breadcrumbs)

            breadcrumbs.record("APP", "STARTUP", "ver=${appVersion(application)} sha=${TelemetryBuildConfig.GIT_SHA}")

            val watchdog = SoftAnrWatchdog(
                onStallDetected = { stalledMs, stack ->
                    recordSoftAnr(stalledMs, stack)
                },
            )
            watchdogRef.set(watchdog)
            watchdog.start()

            // Run integrity audit and drain any pending outbox events off the main thread.
            ioExecutor.execute {
                try {
                    val audit = securityDetector.runStartupIntegrityAudit(application)
                    breadcrumbs.record(
                        "SEC",
                        "STARTUP_AUDIT",
                        "installer=${audit.installerPackage} flags=${audit.flags.size}",
                    )
                    val highRisk = audit.flags.filter { SecurityAnomalyDetector.isHighRiskFlag(it) }
                    if (highRisk.isNotEmpty()) {
                        enqueueAndPush(
                            category = TelemetryCategory.SECURITY_ANOMALY,
                            severity = TelemetrySeverity.CRITICAL,
                            fingerprint = "startup_${highRisk.sorted().joinToString("_")}",
                            title = "Startup integrity anomaly (${highRisk.first()})",
                            summary = "Detected ${highRisk.size} high-risk integrity flag(s): ${highRisk.joinToString(", ")}",
                            extraMetrics = mapOf(
                                "installer" to audit.installerPackage,
                                "signingShaPrefix" to audit.signingSha256.take(12),
                                "debuggable" to audit.isDebuggableBuild.toString(),
                            ),
                            attemptImmediatePush = true,
                        )
                    }
                    if (outbox.pendingCount() > 0) {
                        drainNow(application)
                    }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {
            // Telemetry initialization must never break app startup.
        }
    }

    @JvmStatic
    fun onForegroundChanged(isForeground: Boolean) {
        try {
            watchdogRef.get()?.setForegrounded(isForeground)
            recordBreadcrumb("APP", if (isForeground) "FOREGROUND" else "BACKGROUND")
            if (isForeground) {
                val app = appRef.get() ?: return
                val outbox = outboxRef.get() ?: return
                if (outbox.pendingCount() > 0) {
                    ioExecutor.execute { drainNow(app) }
                }
            }
        } catch (_: Throwable) {}
    }

    @JvmStatic
    fun updateRuntimeContext(modelPath: String?, projectorLoaded: Boolean, inferenceSummary: String?) {
        try {
            activeModelBasename = TelemetryPrivacyGuard.basenameOnly(modelPath)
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
            val (snap, escalated) = healthRegistry.recordFailure(subsystem, errorCode, detail, latencyMs, backend)
            recordBreadcrumb("HEALTH", "${subsystem.wireName}_FAIL", "$errorCode ${detail.take(60)}", latencyMs)
            if (escalated) {
                ioExecutor.execute {
                    enqueueAndPush(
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
                        attemptImmediatePush = false,
                    )
                }
            }
        } catch (_: Throwable) {}
    }

    @JvmStatic
    fun recordTrimMemory(level: Int, usedHeapMb: Long) {
        try {
            recordBreadcrumb("MEM", "TRIM_$level", "usedHeapMb=$usedHeapMb")
            if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
                ioExecutor.execute {
                    enqueueAndPush(
                        category = TelemetryCategory.RUNTIME_ERROR,
                        severity = TelemetrySeverity.WARN,
                        fingerprint = "mem_trim_$level",
                        title = "Critical memory pressure (trim=$level)",
                        summary = "Android signaled critical memory pressure; JVM heap=${usedHeapMb}MB",
                        extraMetrics = mapOf("trimLevel" to level.toString(), "usedHeapMb" to usedHeapMb.toString()),
                        attemptImmediatePush = false,
                    )
                }
            }
        } catch (_: Throwable) {}
    }

    /** Called synchronously from {@link com.notcherry.lfm3pocket.CrashLog} uncaught handler. */
    @JvmStatic
    fun recordUncaughtCrash(threadName: String?, error: Throwable?) {
        try {
            val app = appRef.get() ?: return
            val err = error ?: return
            val sw = StringWriter()
            err.printStackTrace(PrintWriter(sw))
            val stack = sw.toString()
            val topFrame = err.stackTrace.firstOrNull()?.let { "${it.className}.${it.methodName}:${it.lineNumber}" } ?: "unknown"
            val fingerprint = "${err.javaClass.simpleName}_$topFrame"
            breadcrumbsRef.get()?.record("CRASH", err.javaClass.simpleName, "thread=${threadName ?: "?"}")
            breadcrumbsRef.get()?.flushSync()

            val event = buildEvent(
                app = app,
                category = TelemetryCategory.CRASH,
                severity = TelemetrySeverity.CRITICAL,
                fingerprint = fingerprint,
                title = "Uncaught ${err.javaClass.simpleName} on ${threadName ?: "?"}",
                summary = TelemetryPrivacyGuard.sanitizeShort(err.message ?: err.javaClass.name, 260),
                stackOrTrace = stack,
                extraMetrics = mapOf("thread" to (threadName ?: "?"), "topFrame" to topFrame),
            )
            outboxRef.get()?.enqueue(event, bypassRateLimit = true)
            // Schedule WorkManager for guaranteed delivery on restart if process dies immediately.
            TelemetryUploadWorker.schedule(app)
        } catch (_: Throwable) {
            // Never mask the original crash.
        }
    }

    /** Called from {@link com.notcherry.lfm3pocket.CrashLog} when new ApplicationExitInfo entries appear. */
    @JvmStatic
    fun recordProcessExit(reason: String, status: Int, importance: Int, description: String?, trace: String?) {
        try {
            val isInteresting = reason in setOf(
                "CRASH_NATIVE", "CRASH", "ANR", "LOW_MEMORY", "SIGNALED", "EXCESSIVE_RESOURCE", "INIT_FAILURE",
            )
            if (!isInteresting) return
            ioExecutor.execute {
                val sev = if (reason == "CRASH_NATIVE" || reason == "ANR" || reason == "SIGNALED") {
                    TelemetrySeverity.CRITICAL
                } else {
                    TelemetrySeverity.ERROR
                }
                enqueueAndPush(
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
                    attemptImmediatePush = true,
                )
            }
        } catch (_: Throwable) {}
    }

    /** Observe-and-alert hook for malicious inputs, path traversal, or tampering attempts. */
    @JvmStatic
    fun recordSecurityAnomaly(source: String, reasonCode: String, metricDetail: String = "") {
        try {
            val count = securityDetector.recordAbuseSignal(source, reasonCode)
            recordBreadcrumb("SEC", "${source}_$reasonCode", "count=$count $metricDetail")
            ioExecutor.execute {
                enqueueAndPush(
                    category = TelemetryCategory.SECURITY_ANOMALY,
                    severity = TelemetrySeverity.CRITICAL,
                    fingerprint = "abuse_${source}_$reasonCode",
                    title = "Security anomaly: $source / $reasonCode",
                    summary = "Blocked/observed anomalous action in $source ($reasonCode, count=$count). $metricDetail",
                    extraMetrics = mapOf(
                        "source" to source,
                        "reason" to reasonCode,
                        "count" to count.toString(),
                    ),
                    attemptImmediatePush = true,
                )
            }
        } catch (_: Throwable) {}
    }

    private fun recordSoftAnr(stalledMs: Long, mainStack: String) {
        try {
            recordBreadcrumb("WATCHDOG", "SOFT_ANR", "stalledMs=$stalledMs", stalledMs)
            ioExecutor.execute {
                enqueueAndPush(
                    category = TelemetryCategory.SOFT_ANR,
                    severity = TelemetrySeverity.ERROR,
                    fingerprint = "soft_anr_${mainStack.lineSequence().drop(1).firstOrNull()?.trim()?.take(64) ?: "main"}",
                    title = "Main thread stalled for ${stalledMs}ms",
                    summary = "Foreground UI thread missed heartbeat for ${stalledMs}ms while app was active.",
                    stackOrTrace = mainStack,
                    extraMetrics = mapOf("stalledMs" to stalledMs.toString()),
                    attemptImmediatePush = true,
                )
            }
        } catch (_: Throwable) {}
    }

    /**
     * Active Health Self-Check triggered from Developer Mode (or autonomous verification).
     * Probes storage, native JNI bridge, CPU ISA, RAM/thermal, and security integrity, then pushes
     * the full pass/fail matrix to {@code ntfy.sh}.
     */
    fun runHealthSelfCheckAsync(
        context: Context,
        deviceInfoOverride: DiagnosticsReportBuilder.DeviceInfo? = null,
        onComplete: (Boolean, String) -> Unit,
    ) {
        ioExecutor.execute {
            try {
                val app = appRef.get() ?: context.applicationContext as? Application
                if (app == null) {
                    onComplete(false, "TelemetryHub not initialized")
                    return@execute
                }
                val startMs = System.currentTimeMillis()
                val checks = linkedMapOf<String, String>()

                // 1. Native JNI bridge check
                val nativeInfo = try {
                    val info = NativeBridge.nativeBuildInfo()
                    healthRegistry.recordSuccess(SubsystemId.LLM_RUNTIME, 0L, info.take(48))
                    checks["jni_native_bridge"] = "PASS (${info.take(48)})"
                    info
                } catch (e: Throwable) {
                    healthRegistry.recordFailure(SubsystemId.LLM_RUNTIME, "JNI_LOAD_FAIL", e.message ?: "error")
                    checks["jni_native_bridge"] = "FAIL (${e.javaClass.simpleName})"
                    ""
                }

                // 2. CPU ISA probe
                val cpuIsa = try {
                    CpuTopology.cpuIsaSummary()
                } catch (_: Throwable) {
                    "unknown"
                }
                checks["cpu_isa"] = cpuIsa.ifBlank { "unknown" }

                // 3. Internal storage write/read check
                val freeMb = freeStorageMb(app)
                checks["storage_free_mb"] = "${freeMb}MB (${if (freeMb >= 100) "PASS" else "LOW"})"

                // 4. Security integrity check
                val audit = securityDetector.runStartupIntegrityAudit(app)
                val highRisk = audit.flags.filter { SecurityAnomalyDetector.isHighRiskFlag(it) }
                checks["security_integrity"] = if (highRisk.isEmpty()) {
                    "PASS (installer=${audit.installerPackage})"
                } else {
                    "WARN (${highRisk.joinToString(",")})"
                }

                val elapsed = System.currentTimeMillis() - startMs
                val event = buildEvent(
                    app = app,
                    category = TelemetryCategory.SELF_CHECK,
                    severity = if (highRisk.isNotEmpty() || nativeInfo.isEmpty()) TelemetrySeverity.WARN else TelemetrySeverity.INFO,
                    fingerprint = "self_check_${System.currentTimeMillis()}",
                    title = "Health Self-Check (${healthRegistry.summaryLine()})",
                    summary = "Completed on-device self-check in ${elapsed}ms. ${healthRegistry.summaryLine()}",
                    extraMetrics = checks,
                    deviceInfoOverride = deviceInfoOverride,
                )
                val (ok, detail) = pushSingleNow(app, event)
                onComplete(ok, detail)
            } catch (e: Throwable) {
                onComplete(false, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun sendSnapshotNowAsync(
        context: Context,
        deviceInfoOverride: DiagnosticsReportBuilder.DeviceInfo? = null,
        crashLogTail: String = "",
        onComplete: (Boolean, String) -> Unit,
    ) {
        ioExecutor.execute {
            try {
                val app = appRef.get() ?: context.applicationContext as? Application
                if (app == null) {
                    onComplete(false, "TelemetryHub not initialized")
                    return@execute
                }
                val event = buildEvent(
                    app = app,
                    category = TelemetryCategory.HEALTH_SNAPSHOT,
                    severity = TelemetrySeverity.INFO,
                    fingerprint = "snapshot_${System.currentTimeMillis()}",
                    title = "Developer Diagnostic Snapshot",
                    summary = "Manual snapshot · ${healthRegistry.summaryLine()}",
                    stackOrTrace = crashLogTail,
                    deviceInfoOverride = deviceInfoOverride,
                )
                val (ok, detail) = pushSingleNow(app, event)
                onComplete(ok, detail)
            } catch (e: Throwable) {
                onComplete(false, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun sendTestPingAsync(context: Context, onComplete: (Boolean, String) -> Unit) {
        ioExecutor.execute {
            try {
                val app = appRef.get() ?: context.applicationContext as? Application
                if (app == null) {
                    onComplete(false, "TelemetryHub not initialized")
                    return@execute
                }
                val event = buildEvent(
                    app = app,
                    category = TelemetryCategory.DEV_PING,
                    severity = TelemetrySeverity.INFO,
                    fingerprint = "ping_${System.currentTimeMillis()}",
                    title = "Developer Mode Test Ping",
                    summary = "ntfy.sh live monitoring channel verified from device.",
                )
                val (ok, detail) = pushSingleNow(app, event)
                onComplete(ok, detail)
            } catch (e: Throwable) {
                onComplete(false, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** Builds a compact, LLM-ready Markdown diagnostic bundle for pasting directly into cloud chat. */
    fun buildCloudChatBundle(
        context: Context,
        deviceInfoOverride: DiagnosticsReportBuilder.DeviceInfo? = null,
        crashLogTail: String = "",
    ): String {
        val app = appRef.get() ?: context.applicationContext as? Application
        if (app == null) return "TelemetryHub unavailable."
        val event = buildEvent(
            app = app,
            category = TelemetryCategory.HEALTH_SNAPSHOT,
            severity = TelemetrySeverity.INFO,
            fingerprint = "cloud_chat_bundle",
            title = "Cloud-Chat Diagnostic Bundle",
            summary = "Zero-PII bundle · ${healthRegistry.summaryLine()}",
            stackOrTrace = crashLogTail,
            deviceInfoOverride = deviceInfoOverride,
        )
        return TelemetryPrivacyGuard.sanitizeText(event.toMarkdownReport())
    }

    fun configStore(context: Context): TelemetryConfigStore {
        return configRef.get() ?: TelemetryConfigStore(context)
    }

    fun pendingOutboxCount(): Int = outboxRef.get()?.pendingCount() ?: 0

    @JvmStatic
    fun clearAllLocalTelemetry(context: Context) {
        try {
            outboxRef.get()?.clear()
            breadcrumbsRef.get()?.clear()
            healthRegistry.clear()
            securityDetector.clear()
            configStore(context).rotateInstallId()
        } catch (_: Throwable) {}
    }

    private fun enqueueAndPush(
        category: TelemetryCategory,
        severity: TelemetrySeverity,
        fingerprint: String,
        title: String,
        summary: String,
        stackOrTrace: String = "",
        extraMetrics: Map<String, String> = emptyMap(),
        attemptImmediatePush: Boolean,
    ) {
        val app = appRef.get() ?: return
        val outbox = outboxRef.get() ?: return
        val event = buildEvent(app, category, severity, fingerprint, title, summary, stackOrTrace, extraMetrics)
        val file = outbox.enqueue(event) ?: return
        if (attemptImmediatePush) {
            val config = configRef.get() ?: TelemetryConfigStore(app)
            try {
                val res = NtfyPublisher.publish(config.activeTopic(), event)
                if (res.isSuccess) {
                    file.delete()
                    config.recordPushResult(true, "HTTP ${res.statusCode}")
                    return
                }
            } catch (e: Throwable) {
                config.recordPushResult(false, e.message ?: e.javaClass.simpleName)
            }
        }
        TelemetryUploadWorker.schedule(app)
    }

    private fun pushSingleNow(app: Application, event: TelemetryEvent): Pair<Boolean, String> {
        val config = configRef.get() ?: TelemetryConfigStore(app)
        val outbox = outboxRef.get()
        return try {
            val res = NtfyPublisher.publish(config.activeTopic(), event)
            config.recordPushResult(res.isSuccess, "HTTP ${res.statusCode}")
            res.isSuccess to "HTTP ${res.statusCode}"
        } catch (e: Throwable) {
            val err = e.message ?: e.javaClass.simpleName
            config.recordPushResult(false, err)
            outbox?.enqueue(event, bypassRateLimit = true)
            TelemetryUploadWorker.schedule(app)
            false to err
        }
    }

    private fun drainNow(app: Application) {
        val config = configRef.get() ?: TelemetryConfigStore(app)
        val outbox = outboxRef.get() ?: return
        outbox.drain(
            topic = config.activeTopic(),
            onResult = { ok, detail -> config.recordPushResult(ok, detail) },
        )
        if (outbox.pendingCount() > 0) {
            TelemetryUploadWorker.schedule(app)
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
        val config = configRef.get() ?: TelemetryConfigStore(app)
        val res = deviceInfoOverride?.resources ?: DeviceResourceMonitor.sample(app)
        val device = DeviceTelemetrySnapshot(
            appVersion = deviceInfoOverride?.appVersion?.ifBlank { appVersion(app) } ?: appVersion(app),
            gitSha = TelemetryBuildConfig.GIT_SHA,
            installIdHash = config.installIdHash(),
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
            modelBasename = deviceInfoOverride?.modelBasename?.ifBlank { activeModelBasename } ?: activeModelBasename,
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

    private fun appVersion(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0)?.versionName ?: "unknown"
        } catch (_: Throwable) {
            "unknown"
        }
    }

    private fun freeStorageMb(context: Context): Long {
        return try {
            val stat = StatFs(context.filesDir.absolutePath)
            stat.availableBytes / (1024L * 1024L)
        } catch (_: Throwable) {
            0L
        }
    }
}
