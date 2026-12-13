package com.notcherry.lfm3pocket.telemetry

import android.app.Application
import android.content.Context
import com.notcherry.lfm3pocket.CpuTopology
import com.notcherry.lfm3pocket.DiagnosticsReportBuilder
import com.notcherry.lfm3pocket.NativeBridge
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Coordinates opt-in write-only relay uploads for {@link LocalTelemetryHub} (ADR 0069).
 *
 * Strictly inert while {@link TelemetryConfigStore#isOptInEnabled()} is false: zero network calls
 * and zero outbox files are created unless the user explicitly opts in via Settings.
 */
object OptInTelemetryController {
    private val appRef = AtomicReference<Application?>()
    private val configRef = AtomicReference<TelemetryConfigStore?>()
    private val outboxRef = AtomicReference<TelemetryOutbox?>()

    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "hanami-relay-io").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    @JvmStatic
    fun init(application: Application) {
        try {
            if (!appRef.compareAndSet(null, application)) return
            val config = TelemetryConfigStore(application)
            val outbox = TelemetryOutbox(File(application.filesDir, TelemetryOutbox.DIR_NAME))
            configRef.set(config)
            outboxRef.set(outbox)

            LocalTelemetryHub.setEventSink { event, urgent ->
                handleEvent(application, event, urgent)
            }

            if (config.isOptInEnabled() && config.activeRelayUrl().isNotBlank() && outbox.pendingCount() > 0) {
                TelemetryUploadWorker.schedule(application)
            }
        } catch (_: Throwable) {}
    }

    fun configStore(context: Context): TelemetryConfigStore {
        return configRef.get() ?: TelemetryConfigStore(context)
    }

    fun pendingOutboxCount(): Int = outboxRef.get()?.pendingCount() ?: 0

    fun setOptInEnabled(context: Context, enabled: Boolean) {
        val cfg = configStore(context)
        cfg.setOptInEnabled(enabled)
        if (!enabled) {
            TelemetryUploadWorker.cancel(context)
            outboxRef.get()?.clear()
        } else if (cfg.activeRelayUrl().isNotBlank() && pendingOutboxCount() > 0) {
            TelemetryUploadWorker.schedule(context)
        }
    }

    fun clearOutbox() {
        try {
            outboxRef.get()?.clear()
        } catch (_: Throwable) {}
    }

    private fun handleEvent(app: Application, event: TelemetryEvent, urgent: Boolean) {
        val cfg = configRef.get() ?: TelemetryConfigStore(app)
        val relayUrl = cfg.activeRelayUrl()
        if (!cfg.isOptInEnabled() || relayUrl.isBlank()) return

        val outbox = outboxRef.get() ?: return
        if (event.category == TelemetryCategory.CRASH) {
            if (!cfg.shouldAcceptPersistentFingerprint("crash:${event.fingerprint}")) return
            outbox.enqueue(event, bypassRateLimit = true)
            TelemetryUploadWorker.schedule(app)
            return
        }
        if (urgent) {
            if (!outbox.shouldAcceptUrgentFingerprint(event)) return
            ioExecutor.execute {
                if (!cfg.isOptInEnabled()) return@execute
                try {
                    val res = RelayPublisher.publish(relayUrl, event)
                    cfg.recordPushResult(true, "HTTP ${res.statusCode}")
                } catch (e: RelayPublisher.HttpPublishException) {
                    cfg.recordPushResult(false, e.message ?: "HTTP ${e.statusCode}")
                    if (!e.isPermanentClientError && cfg.isOptInEnabled()) {
                        outbox.enqueue(event, bypassRateLimit = true)
                        TelemetryUploadWorker.schedule(app)
                    }
                } catch (e: Throwable) {
                    cfg.recordPushResult(false, e.message ?: e.javaClass.simpleName)
                    if (cfg.isOptInEnabled()) {
                        outbox.enqueue(event, bypassRateLimit = true)
                        TelemetryUploadWorker.schedule(app)
                    }
                }
            }
        } else {
            ioExecutor.execute {
                if (!cfg.isOptInEnabled()) return@execute
                if (outbox.enqueue(event) != null) {
                    TelemetryUploadWorker.schedule(app)
                }
            }
        }
    }

    fun buildConsentPreviewJsonAsync(
        context: Context,
        deviceInfoSupplier: (() -> DiagnosticsReportBuilder.DeviceInfo?)?,
        crashLogSupplier: () -> String,
        onReady: (relayUrl: String, previewJson: String) -> Unit,
    ) {
        ioExecutor.execute {
            val relayUrl = configStore(context).activeRelayUrl()
            val sampleEvent = LocalTelemetryHub.buildSnapshotEvent(
                context = context,
                category = TelemetryCategory.HEALTH_SNAPSHOT,
                severity = TelemetrySeverity.INFO,
                title = "Consent Preview Snapshot",
                summary = LocalTelemetryHub.healthRegistry.summaryLine(),
                deviceInfoOverride = try { deviceInfoSupplier?.invoke() } catch (_: Throwable) { null },
                crashLogTail = try { crashLogSupplier() } catch (_: Throwable) { "" },
            )
            val json = try {
                sampleEvent?.toJson()?.toString(2) ?: "{}"
            } catch (_: Throwable) {
                "{}"
            }
            onReady(relayUrl, json)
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
                val cfg = configStore(context)
                val relayUrl = cfg.activeRelayUrl()
                if (!cfg.isOptInEnabled()) {
                    onComplete(false, "Opt-in telemetry is OFF")
                    return@execute
                }
                if (relayUrl.isBlank()) {
                    onComplete(false, "Configure an HTTPS relay URL first")
                    return@execute
                }
                val event = LocalTelemetryHub.buildSnapshotEvent(
                    context = context,
                    category = TelemetryCategory.HEALTH_SNAPSHOT,
                    severity = TelemetrySeverity.INFO,
                    title = "Developer Diagnostic Snapshot",
                    summary = "Manual snapshot · ${LocalTelemetryHub.healthRegistry.summaryLine()}",
                    deviceInfoOverride = deviceInfoOverride,
                    crashLogTail = crashLogTail,
                ) ?: run {
                    onComplete(false, "Diagnostics unavailable")
                    return@execute
                }
                val res = RelayPublisher.publish(relayUrl, event)
                cfg.recordPushResult(true, "HTTP ${res.statusCode}")
                onComplete(true, "HTTP ${res.statusCode}")
            } catch (e: Throwable) {
                val msg = e.message ?: e.javaClass.simpleName
                configStore(context).recordPushResult(false, msg)
                onComplete(false, msg)
            }
        }
    }

    fun runHealthSelfCheckAsync(
        context: Context,
        deviceInfoOverride: DiagnosticsReportBuilder.DeviceInfo? = null,
        onComplete: (Boolean, String) -> Unit,
    ) {
        ioExecutor.execute {
            try {
                val cfg = configStore(context)
                val relayUrl = cfg.activeRelayUrl()
                if (!cfg.isOptInEnabled()) {
                    onComplete(false, "Opt-in telemetry is OFF")
                    return@execute
                }
                if (relayUrl.isBlank()) {
                    onComplete(false, "Configure an HTTPS relay URL first")
                    return@execute
                }
                val checks = linkedMapOf<String, String>()
                try {
                    val info = NativeBridge.nativeBuildInfo()
                    LocalTelemetryHub.healthRegistry.recordSuccess(SubsystemId.LLM_RUNTIME, 0L, info.take(48))
                    checks["jni_native_bridge"] = "PASS"
                } catch (e: Throwable) {
                    LocalTelemetryHub.healthRegistry.recordFailure(SubsystemId.LLM_RUNTIME, "JNI_LOAD_FAIL", e.message ?: "error")
                    checks["jni_native_bridge"] = "FAIL (${e.javaClass.simpleName})"
                }
                checks["cpu_isa"] = try { CpuTopology.cpuIsaSummary().ifBlank { "unknown" } } catch (_: Throwable) { "unknown" }
                val audit = LocalTelemetryHub.securityDetector.runStartupIntegrityAudit(context)
                val highRisk = audit.flags.filter { SecurityAnomalyDetector.isHighRiskFlag(it) }
                checks["integrity"] = if (highRisk.isEmpty()) "PASS (${audit.installerPackage})" else "WARN (${highRisk.joinToString(",")})"

                val event = LocalTelemetryHub.buildSnapshotEvent(
                    context = context,
                    category = TelemetryCategory.SELF_CHECK,
                    severity = if (highRisk.isNotEmpty()) TelemetrySeverity.WARN else TelemetrySeverity.INFO,
                    title = "Health Self-Check (${LocalTelemetryHub.healthRegistry.summaryLine()})",
                    summary = "Completed on-device self-check. ${LocalTelemetryHub.healthRegistry.summaryLine()}",
                    deviceInfoOverride = deviceInfoOverride,
                    extraMetrics = checks,
                ) ?: run {
                    onComplete(false, "Diagnostics unavailable")
                    return@execute
                }
                val res = RelayPublisher.publish(relayUrl, event)
                cfg.recordPushResult(true, "HTTP ${res.statusCode}")
                onComplete(true, "HTTP ${res.statusCode}")
            } catch (e: Throwable) {
                val msg = e.message ?: e.javaClass.simpleName
                configStore(context).recordPushResult(false, msg)
                onComplete(false, msg)
            }
        }
    }
}
