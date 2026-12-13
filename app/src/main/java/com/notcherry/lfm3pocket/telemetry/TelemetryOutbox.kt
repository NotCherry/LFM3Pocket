package com.notcherry.lfm3pocket.telemetry

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Race-free, offline-resilient persistent telemetry outbox (ADR 0069).
 *
 * - Atomically claims {@code .json} -> {@code .sending} before network send so concurrent workers
 *   never double-deliver the same event (stale {@code .sending} > 5 min are recovered automatically).
 * - Evicts permanent 4xx poison messages (400/401/403/404/413/422) so one bad payload can never
 *   head-of-line block the FIFO queue.
 * - Stops draining on transient failures (IO, 429 with {@code Retry-After}, 5xx) and releases
 *   {@code .sending} back to {@code .json} for WorkManager backoff retry.
 */
class TelemetryOutbox(
    private val outboxDir: File,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val maxFiles: Int = MAX_FILES,
    private val maxTotalBytes: Long = MAX_TOTAL_BYTES,
    private val dedupeWindowMs: Long = DEDUPE_WINDOW_MS,
    private val minNonCriticalIntervalMs: Long = MIN_NON_CRITICAL_INTERVAL_MS,
) {
    data class DrainOutcome(
        val sentCount: Int,
        val evictedPoisonCount: Int,
        val transientFailure: Boolean,
        val retryAfterSeconds: Long = 0L,
    )

    private val lock = Any()
    private val recentFingerprints = ConcurrentHashMap<String, Long>()
    @Volatile private var lastNonCriticalEnqueueMs: Long = 0L

    fun enqueue(event: TelemetryEvent, bypassRateLimit: Boolean = false): File? = synchronized(lock) {
        val now = clockMs()
        val dedupeKey = "${event.category.wireName}:${event.fingerprint}"
        val isManual = bypassRateLimit ||
            event.category == TelemetryCategory.SELF_CHECK ||
            event.category == TelemetryCategory.HEALTH_SNAPSHOT

        if (!isManual) {
            val prev = recentFingerprints[dedupeKey]
            if (prev != null && now - prev < dedupeWindowMs) return null
            val isUrgent = event.severity == TelemetrySeverity.CRITICAL ||
                event.category == TelemetryCategory.CRASH ||
                event.category == TelemetryCategory.NATIVE_EXIT ||
                event.category == TelemetryCategory.SECURITY_ANOMALY
            if (!isUrgent && lastNonCriticalEnqueueMs > 0L && now - lastNonCriticalEnqueueMs < minNonCriticalIntervalMs) {
                return null
            }
            recentFingerprints[dedupeKey] = now
            if (!isUrgent) lastNonCriticalEnqueueMs = now
            pruneOldFingerprints(now)
        }

        try {
            if (!outboxDir.exists()) outboxDir.mkdirs()
            val safeId = event.id.replace(Regex("[^A-Za-z0-9_-]"), "").take(24).ifEmpty { "evt" }
            val filename = String.format(Locale.US, "%013d_%s_%s.json", event.timestampMs, event.category.wireName, safeId)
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
        recoverStaleClaims()
        outboxDir.listFiles { _, name -> name.endsWith(".json") }
            ?.sortedBy { it.name }
            ?: emptyList()
    }

    fun pendingCount(): Int = pendingFiles().size

    fun drain(
        relayUrl: String,
        transport: RelayPublisher.Transport = RelayPublisher.HTTP_TRANSPORT,
        maxBatch: Int = 10,
        onResult: ((Boolean, String) -> Unit)? = null,
    ): DrainOutcome {
        val candidates = pendingFiles().take(maxBatch)
        var sent = 0
        var evicted = 0
        for (file in candidates) {
            val claimed = claimFile(file) ?: continue
            val event = readEvent(claimed)
            if (event == null) {
                claimed.delete()
                evicted++
                continue
            }
            try {
                val res = RelayPublisher.publish(relayUrl, event, transport)
                claimed.delete()
                sent++
                onResult?.invoke(true, "HTTP ${res.statusCode}")
            } catch (httpErr: RelayPublisher.HttpPublishException) {
                if (httpErr.isPermanentClientError) {
                    claimed.delete()
                    evicted++
                    onResult?.invoke(false, "Evicted HTTP ${httpErr.statusCode}")
                    continue
                }
                releaseClaim(claimed, file)
                onResult?.invoke(false, httpErr.message ?: "HTTP ${httpErr.statusCode}")
                return DrainOutcome(sent, evicted, transientFailure = true, retryAfterSeconds = httpErr.retryAfterSeconds)
            } catch (e: Throwable) {
                releaseClaim(claimed, file)
                onResult?.invoke(false, e.message ?: e.javaClass.simpleName)
                return DrainOutcome(sent, evicted, transientFailure = true)
            }
        }
        return DrainOutcome(sent, evicted, transientFailure = false)
    }

    fun clear() = synchronized(lock) {
        recentFingerprints.clear()
        lastNonCriticalEnqueueMs = 0L
        outboxDir.listFiles { _, name -> name.endsWith(".json") || name.endsWith(".sending") || name.endsWith(".tmp") }
            ?.forEach { it.delete() }
    }

    /** Deduplicates direct urgent sends against the same sliding 5-minute window as outbox enqueue. */
    fun shouldAcceptUrgentFingerprint(event: TelemetryEvent): Boolean = synchronized(lock) {
        val now = clockMs()
        val dedupeKey = "${event.category.wireName}:${event.fingerprint}"
        val prev = recentFingerprints[dedupeKey]
        if (prev != null && now - prev < dedupeWindowMs) return false
        recentFingerprints[dedupeKey] = now
        pruneOldFingerprints(now)
        true
    }

    private fun claimFile(source: File): File? = synchronized(lock) {
        if (!source.isFile) return null
        val claimed = File(source.parentFile, source.name.removeSuffix(".json") + ".sending")
        if (source.renameTo(claimed)) {
            // Refresh mtime so offline files older than STALE_CLAIM_MS are not reclaimed mid-send.
            claimed.setLastModified(clockMs())
            claimed
        } else {
            null
        }
    }

    private fun releaseClaim(claimed: File, original: File) = synchronized(lock) {
        if (claimed.isFile && !claimed.renameTo(original)) {
            claimed.delete()
        }
    }

    private fun recoverStaleClaims() {
        val now = clockMs()
        val stale = outboxDir.listFiles { _, name -> name.endsWith(".sending") } ?: return
        for (f in stale) {
            if (now - f.lastModified() >= STALE_CLAIM_MS) {
                val restored = File(f.parentFile, f.name.removeSuffix(".sending") + ".json")
                f.renameTo(restored)
            }
        }
    }

    private fun enforceQuota() {
        val files = outboxDir.listFiles { _, name -> name.endsWith(".json") }
            ?.sortedBy { it.name }
            ?.toMutableList() ?: return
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
            if (now - iter.next().value > dedupeWindowMs) iter.remove()
        }
    }

    companion object {
        const val DIR_NAME = "telemetry-outbox"
        const val MAX_FILES = 50
        const val MAX_TOTAL_BYTES = 2L * 1024L * 1024L
        const val DEDUPE_WINDOW_MS = 5L * 60L * 1000L
        const val MIN_NON_CRITICAL_INTERVAL_MS = 30_000L
        private const val STALE_CLAIM_MS = 5L * 60L * 1000L

        internal fun readEvent(file: File): TelemetryEvent? = try {
            val obj = JSONObject(file.readText(StandardCharsets.UTF_8))
            val devObj = obj.optJSONObject("device") ?: JSONObject()
            val device = DeviceTelemetrySnapshot(
                appVersion = devObj.optString("appVersion", "unknown"),
                sessionId = devObj.optString("sessionId", "ephemeral"),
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
                modelExtension = devObj.optString("modelKind", ""),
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
