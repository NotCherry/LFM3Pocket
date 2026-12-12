package com.notcherry.lfm3pocket.telemetry

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/**
 * Offline-resilient persistent telemetry outbox with deduplication, rate limiting, and bounded
 * disk quota (max 50 files / 2 MB, FIFO eviction) (ADR 0067).
 */
class TelemetryOutbox(
    private val outboxDir: File,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val maxFiles: Int = MAX_FILES,
    private val maxTotalBytes: Long = MAX_TOTAL_BYTES,
    private val dedupeWindowMs: Long = DEDUPE_WINDOW_MS,
    private val minNonCriticalIntervalMs: Long = MIN_NON_CRITICAL_INTERVAL_MS,
) {
    private val lock = Any()
    private val recentFingerprints = ConcurrentHashMap<String, Long>()
    @Volatile private var lastNonCriticalEnqueueMs: Long = 0L

    /**
     * Persists a sanitized event to the outbox unless suppressed by dedupe or rate limiting.
     * Critical crashes, security anomalies, and explicit developer triggers bypass the
     * non-critical pacing interval (while still deduplicating identical rapid repeats).
     */
    fun enqueue(event: TelemetryEvent, bypassRateLimit: Boolean = false): File? = synchronized(lock) {
        val now = clockMs()
        val dedupeKey = "${event.category.wireName}:${event.fingerprint}"
        val isManual = bypassRateLimit ||
            event.category == TelemetryCategory.DEV_PING ||
            event.category == TelemetryCategory.SELF_CHECK ||
            event.category == TelemetryCategory.HEALTH_SNAPSHOT

        if (!isManual) {
            val prev = recentFingerprints[dedupeKey]
            if (prev != null && now - prev < dedupeWindowMs) {
                return null
            }
            val isUrgent = event.severity == TelemetrySeverity.CRITICAL ||
                event.category == TelemetryCategory.CRASH ||
                event.category == TelemetryCategory.NATIVE_EXIT ||
                event.category == TelemetryCategory.SECURITY_ANOMALY
            if (!isUrgent && lastNonCriticalEnqueueMs > 0L && now - lastNonCriticalEnqueueMs < minNonCriticalIntervalMs) {
                return null
            }
            recentFingerprints[dedupeKey] = now
            if (!isUrgent) {
                lastNonCriticalEnqueueMs = now
            }
            pruneOldFingerprints(now)
        }

        try {
            if (!outboxDir.exists()) outboxDir.mkdirs()
            val safeId = event.id.replace(Regex("[^A-Za-z0-9_-]"), "").take(24).ifEmpty { "evt" }
            val filename = String.format(java.util.Locale.US, "%013d_%s_%s.json", event.timestampMs, event.category.wireName, safeId)
            val target = File(outboxDir, filename)
            val tmp = File(outboxDir, "$filename.tmp")
            val jsonText = event.toJson().toString()
            tmp.writeText(jsonText, StandardCharsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(jsonText, StandardCharsets.UTF_8)
                tmp.delete()
            }
            enforceQuota()
            target
        } catch (_: Throwable) {
            null
        }
    }

    fun pendingFiles(): List<File> = synchronized(lock) {
        if (!outboxDir.isDirectory) return emptyList()
        outboxDir.listFiles { _, name -> name.endsWith(".json") }
            ?.sortedBy { it.name }
            ?: emptyList()
    }

    fun pendingCount(): Int = pendingFiles().size

    /**
     * Drains up to {@code maxBatch} pending outbox files via {@code publisher}.
     * Successfully sent files are deleted; transient network failures stop the drain so
     * WorkManager can retry with backoff.
     */
    fun drain(
        topic: String,
        transport: NtfyPublisher.Transport = NtfyPublisher.HTTP_TRANSPORT,
        maxBatch: Int = 10,
        onResult: ((Boolean, String) -> Unit)? = null,
    ): Int {
        val files = pendingFiles().take(maxBatch)
        var sent = 0
        for (file in files) {
            val event = readEvent(file)
            if (event == null) {
                file.delete()
                continue
            }
            try {
                val res = NtfyPublisher.publish(topic, event, transport)
                if (res.isSuccess) {
                    file.delete()
                    sent++
                    onResult?.invoke(true, "HTTP ${res.statusCode}")
                } else {
                    onResult?.invoke(false, "HTTP ${res.statusCode}")
                    break
                }
            } catch (e: Throwable) {
                onResult?.invoke(false, e.message ?: e.javaClass.simpleName)
                break
            }
        }
        return sent
    }

    fun clear() = synchronized(lock) {
        recentFingerprints.clear()
        lastNonCriticalEnqueueMs = 0L
        pendingFiles().forEach { it.delete() }
    }

    private fun enforceQuota() {
        val files = pendingFiles().toMutableList()
        var totalBytes = files.sumOf { it.length() }
        while (files.size > maxFiles || totalBytes > maxTotalBytes) {
            val oldest = files.removeAt(0)
            totalBytes -= oldest.length()
            oldest.delete()
        }
    }

    private fun pruneOldFingerprints(now: Long) {
        if (recentFingerprints.size < 128) return
        val iter = recentFingerprints.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (now - entry.value > dedupeWindowMs) iter.remove()
        }
    }

    companion object {
        const val DIR_NAME = "telemetry-outbox"
        const val MAX_FILES = 50
        const val MAX_TOTAL_BYTES = 2L * 1024L * 1024L
        const val DEDUPE_WINDOW_MS = 5L * 60L * 1000L
        const val MIN_NON_CRITICAL_INTERVAL_MS = 30_000L

        internal fun readEvent(file: File): TelemetryEvent? {
            return try {
                val obj = JSONObject(file.readText(StandardCharsets.UTF_8))
                val devObj = obj.optJSONObject("device") ?: JSONObject()
                val device = DeviceTelemetrySnapshot(
                    appVersion = devObj.optString("appVersion", "unknown"),
                    gitSha = devObj.optString("gitSha", "unknown"),
                    installIdHash = devObj.optString("installId", "unknown"),
                    deviceModel = devObj.optString("device", "unknown"),
                    androidSdk = devObj.optInt("sdk", 0),
                    androidRelease = devObj.optString("android", ""),
                    abis = devObj.optString("abis", ""),
                    totalRamMb = devObj.optLong("totalRamMb", 0L),
                    availRamMb = devObj.optLong("availRamMb", 0L),
                    appRssMb = devObj.optLong("appRssMb", 0L),
                    lowMemory = devObj.optBoolean("lowMemory", false),
                    thermalState = devObj.optString("thermal", "unknown"),
                    freeStorageMb = devObj.optLong("freeStorageMb", 0L),
                    modelBasename = devObj.optString("model", ""),
                    projectorLoaded = devObj.optBoolean("projectorLoaded", false),
                    inferenceSummary = devObj.optString("inference", ""),
                )
                val healthArr = obj.optJSONArray("health") ?: JSONArray()
                val health = mutableListOf<SubsystemHealthSnapshot>()
                for (i in 0 until healthArr.length()) {
                    val h = healthArr.optJSONObject(i) ?: continue
                    val sub = SubsystemId.entries.firstOrNull { it.wireName == h.optString("subsystem") } ?: continue
                    val st = HealthStatus.entries.firstOrNull { it.wireName == h.optString("status") } ?: HealthStatus.UNKNOWN
                    health.add(
                        SubsystemHealthSnapshot(
                            subsystem = sub,
                            status = st,
                            okCount = h.optInt("okCount", 0),
                            failCount = h.optInt("failCount", 0),
                            lastOkMs = h.optLong("lastOkMs", 0L),
                            lastFailMs = h.optLong("lastFailMs", 0L),
                            lastLatencyMs = h.optLong("lastLatencyMs", 0L),
                            activeBackend = h.optString("backend", ""),
                            lastErrorCode = h.optString("errorCode", ""),
                            lastErrorDetail = h.optString("errorDetail", ""),
                        ),
                    )
                }
                val flagsArr = obj.optJSONArray("securityFlags") ?: JSONArray()
                val flags = (0 until flagsArr.length()).mapNotNull { flagsArr.optString(it).takeIf { s -> s.isNotEmpty() } }
                val bcArr = obj.optJSONArray("breadcrumbs") ?: JSONArray()
                val breadcrumbs = mutableListOf<BreadcrumbEntry>()
                for (i in 0 until bcArr.length()) {
                    val b = bcArr.optJSONObject(i) ?: continue
                    breadcrumbs.add(
                        BreadcrumbEntry(
                            timestampMs = b.optLong("ts", 0L),
                            category = b.optString("cat", "SYS"),
                            action = b.optString("act", "EVENT"),
                            detail = b.optString("d", ""),
                            durationMs = b.optLong("ms", 0L),
                        ),
                    )
                }
                val metricsObj = obj.optJSONObject("metrics")
                val metrics = linkedMapOf<String, String>()
                if (metricsObj != null) {
                    val keys = metricsObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        metrics[k] = metricsObj.optString(k, "")
                    }
                }
                val cat = TelemetryCategory.entries.firstOrNull { it.wireName == obj.optString("category") }
                    ?: TelemetryCategory.RUNTIME_ERROR
                val sev = TelemetrySeverity.entries.firstOrNull { it.label == obj.optString("severity") }
                    ?: TelemetrySeverity.INFO
                TelemetryEvent(
                    id = obj.optString("id", "evt"),
                    timestampMs = obj.optLong("tsMs", file.lastModified()),
                    category = cat,
                    severity = sev,
                    fingerprint = obj.optString("fingerprint", "unknown"),
                    title = obj.optString("title", "Hanami Event"),
                    summary = obj.optString("summary", ""),
                    device = device,
                    healthMatrix = health,
                    securityFlags = flags,
                    breadcrumbs = breadcrumbs,
                    stackOrTrace = obj.optString("trace", ""),
                    extraMetrics = metrics,
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}
