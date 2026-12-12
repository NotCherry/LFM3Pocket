package com.notcherry.lfm3pocket.telemetry

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Strongly typed, strictly sanitized telemetry data models (ADR 0067).
 *
 * Privacy contract: no field in this file may ever hold chat prompts, assistant replies,
 * attachment/document bodies, contacts, calendar titles, or raw credentials.
 */
enum class TelemetrySeverity(val ntfyPriority: Int, val label: String) {
    INFO(2, "info"),
    WARN(3, "warn"),
    ERROR(4, "error"),
    CRITICAL(5, "critical"),
}

enum class TelemetryCategory(val wireName: String, val defaultTags: String) {
    CRASH("crash", "boom,android"),
    NATIVE_EXIT("native_exit", "skull,android"),
    SOFT_ANR("soft_anr", "hourglass,warning"),
    RUNTIME_ERROR("runtime_error", "x,wrench"),
    HEALTH_SNAPSHOT("health_snapshot", "stethoscope,clipboard"),
    SECURITY_ANOMALY("security_anomaly", "rotating_light,shield"),
    SELF_CHECK("self_check", "white_check_mark,microscope"),
    DEV_PING("dev_ping", "satellite,wave"),
}

enum class SubsystemId(val wireName: String, val displayName: String) {
    LLM_RUNTIME("llm_runtime", "LLM Runtime"),
    VISION_PROJECTOR("vision_projector", "Vision Projector"),
    STT_ENGINE("stt_engine", "STT Engine"),
    TTS_ENGINE("tts_engine", "TTS Engine"),
    DICTATION_ASR("dictation_asr", "Dictation ASR"),
    DIARIZATION("diarization", "Speaker Diarization"),
    ROOM_HISTORY("room_history", "Room History DB"),
    ATTACHMENT_IMPORT("attachment_import", "Attachment Import"),
    MODEL_IMPORT("model_import", "Model Import"),
    TOOL_DISPATCH("tool_dispatch", "Tool Dispatch"),
    WORKSPACE_FS("workspace_fs", "Workspace FS"),
    WEB_SEARCH("web_search", "Web Search"),
    MCP_BRIDGE("mcp_bridge", "MCP Bridge"),
    BACKGROUND_SERVICE("background_service", "Background Service"),
}

enum class HealthStatus(val wireName: String, val badge: String) {
    UNKNOWN("unknown", "UNTESTED"),
    HEALTHY("healthy", "HEALTHY"),
    DEGRADED("degraded", "DEGRADED"),
    FAILED("failed", "FAILED"),
}

data class SubsystemHealthSnapshot(
    val subsystem: SubsystemId,
    val status: HealthStatus,
    val okCount: Int,
    val failCount: Int,
    val lastOkMs: Long,
    val lastFailMs: Long,
    val lastLatencyMs: Long,
    val activeBackend: String,
    val lastErrorCode: String,
    val lastErrorDetail: String,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("subsystem", subsystem.wireName)
        put("status", status.wireName)
        put("okCount", okCount)
        put("failCount", failCount)
        if (lastOkMs > 0L) put("lastOkMs", lastOkMs)
        if (lastFailMs > 0L) put("lastFailMs", lastFailMs)
        if (lastLatencyMs > 0L) put("lastLatencyMs", lastLatencyMs)
        if (activeBackend.isNotEmpty()) put("backend", TelemetryPrivacyGuard.sanitizeShort(activeBackend, 64))
        if (lastErrorCode.isNotEmpty()) put("errorCode", TelemetryPrivacyGuard.sanitizeShort(lastErrorCode, 64))
        if (lastErrorDetail.isNotEmpty()) put("errorDetail", TelemetryPrivacyGuard.sanitizeShort(lastErrorDetail, 200))
    }
}

data class BreadcrumbEntry(
    val timestampMs: Long,
    val category: String,
    val action: String,
    val detail: String = "",
    val durationMs: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("ts", timestampMs)
        put("cat", TelemetryPrivacyGuard.sanitizeShort(category, 32))
        put("act", TelemetryPrivacyGuard.sanitizeShort(action, 48))
        if (durationMs > 0L) put("ms", durationMs)
        if (detail.isNotEmpty()) put("d", TelemetryPrivacyGuard.sanitizeShort(detail, 180))
    }

    fun formatCompact(): String {
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val sb = StringBuilder()
        sb.append(fmt.format(Date(timestampMs)))
            .append(" [").append(TelemetryPrivacyGuard.sanitizeShort(category, 32))
            .append('/').append(TelemetryPrivacyGuard.sanitizeShort(action, 48)).append(']')
        if (durationMs > 0L) sb.append(' ').append(durationMs).append("ms")
        if (detail.isNotEmpty()) sb.append(" · ").append(TelemetryPrivacyGuard.sanitizeShort(detail, 180))
        return sb.toString()
    }

    companion object {
        fun fromJsonLine(line: String): BreadcrumbEntry? {
            return try {
                val obj = JSONObject(line)
                BreadcrumbEntry(
                    timestampMs = obj.optLong("ts", 0L),
                    category = obj.optString("cat", "SYS"),
                    action = obj.optString("act", "EVENT"),
                    detail = obj.optString("d", ""),
                    durationMs = obj.optLong("ms", 0L),
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}

data class DeviceTelemetrySnapshot(
    val appVersion: String,
    val gitSha: String,
    val installIdHash: String,
    val deviceModel: String,
    val androidSdk: Int,
    val androidRelease: String,
    val abis: String,
    val totalRamMb: Long,
    val availRamMb: Long,
    val appRssMb: Long,
    val lowMemory: Boolean,
    val thermalState: String,
    val freeStorageMb: Long,
    val modelBasename: String,
    val projectorLoaded: Boolean,
    val inferenceSummary: String,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("appVersion", TelemetryPrivacyGuard.sanitizeShort(appVersion, 48))
        put("gitSha", TelemetryPrivacyGuard.sanitizeShort(gitSha, 20))
        put("installId", TelemetryPrivacyGuard.sanitizeShort(installIdHash, 24))
        put("device", TelemetryPrivacyGuard.sanitizeShort(deviceModel, 80))
        put("sdk", androidSdk)
        put("android", TelemetryPrivacyGuard.sanitizeShort(androidRelease, 24))
        put("abis", TelemetryPrivacyGuard.sanitizeShort(abis, 64))
        put("totalRamMb", totalRamMb)
        put("availRamMb", availRamMb)
        put("appRssMb", appRssMb)
        put("lowMemory", lowMemory)
        put("thermal", TelemetryPrivacyGuard.sanitizeShort(thermalState, 24))
        put("freeStorageMb", freeStorageMb)
        put("model", TelemetryPrivacyGuard.basenameOnly(modelBasename))
        put("projectorLoaded", projectorLoaded)
        put("inference", TelemetryPrivacyGuard.sanitizeShort(inferenceSummary, 240))
    }
}

data class TelemetryEvent(
    val id: String,
    val timestampMs: Long,
    val category: TelemetryCategory,
    val severity: TelemetrySeverity,
    val fingerprint: String,
    val title: String,
    val summary: String,
    val device: DeviceTelemetrySnapshot,
    val healthMatrix: List<SubsystemHealthSnapshot>,
    val securityFlags: List<String>,
    val breadcrumbs: List<BreadcrumbEntry>,
    val stackOrTrace: String = "",
    val extraMetrics: Map<String, String> = emptyMap(),
) {
    fun isoTimestampUtc(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(timestampMs))
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("schema", 1)
        put("id", TelemetryPrivacyGuard.sanitizeShort(id, 48))
        put("tsUtc", isoTimestampUtc())
        put("tsMs", timestampMs)
        put("category", category.wireName)
        put("severity", severity.label)
        put("priority", severity.ntfyPriority)
        put("tags", category.defaultTags)
        put("fingerprint", TelemetryPrivacyGuard.sanitizeShort(fingerprint, 96))
        put("title", TelemetryPrivacyGuard.sanitizeShort(title, 140))
        put("summary", TelemetryPrivacyGuard.sanitizeShort(summary, 300))
        put("device", device.toJson())
        put("health", JSONArray().apply { healthMatrix.forEach { put(it.toJson()) } })
        put("securityFlags", JSONArray().apply {
            securityFlags.forEach { put(TelemetryPrivacyGuard.sanitizeShort(it, 96)) }
        })
        put("breadcrumbs", JSONArray().apply {
            breadcrumbs.takeLast(40).forEach { put(it.toJson()) }
        })
        if (stackOrTrace.isNotBlank()) {
            put("trace", TelemetryPrivacyGuard.sanitizeTrace(stackOrTrace, 6_000))
        }
        if (extraMetrics.isNotEmpty()) {
            put("metrics", JSONObject().apply {
                extraMetrics.forEach { (k, v) ->
                    put(
                        TelemetryPrivacyGuard.sanitizeShort(k, 48),
                        TelemetryPrivacyGuard.sanitizeShort(v, 180),
                    )
                }
            })
        }
    }

    fun toMarkdownReport(): String {
        val sb = StringBuilder(2048)
        sb.append("## Hanami [").append(category.wireName.uppercase(Locale.US))
            .append("] · ").append(TelemetryPrivacyGuard.sanitizeShort(title, 140)).append('\n')
        sb.append("- **Time (UTC):** ").append(isoTimestampUtc())
            .append(" · **Severity:** ").append(severity.label)
            .append(" · **Install:** `").append(TelemetryPrivacyGuard.sanitizeShort(device.installIdHash, 24)).append("`\n")
        sb.append("- **App:** ").append(TelemetryPrivacyGuard.sanitizeShort(device.appVersion, 48))
            .append(" (`").append(TelemetryPrivacyGuard.sanitizeShort(device.gitSha, 20)).append("`)\n")
        sb.append("- **Device:** ").append(TelemetryPrivacyGuard.sanitizeShort(device.deviceModel, 80))
            .append(" (Android ").append(TelemetryPrivacyGuard.sanitizeShort(device.androidRelease, 24))
            .append(", SDK ").append(device.androidSdk).append(", ").append(TelemetryPrivacyGuard.sanitizeShort(device.abis, 64)).append(")\n")
        sb.append("- **Resources:** RAM ").append(device.availRamMb).append('/').append(device.totalRamMb)
            .append(" MB free (RSS ").append(device.appRssMb).append(" MB, lowMem=").append(device.lowMemory)
            .append(") · thermal=").append(TelemetryPrivacyGuard.sanitizeShort(device.thermalState, 24))
            .append(" · freeStorage=").append(device.freeStorageMb).append(" MB\n")
        sb.append("- **Model:** `").append(TelemetryPrivacyGuard.basenameOnly(device.modelBasename).ifEmpty { "none" })
            .append("` (projector=").append(if (device.projectorLoaded) "loaded" else "none").append(")\n")
        if (device.inferenceSummary.isNotBlank()) {
            sb.append("- **Inference:** `").append(TelemetryPrivacyGuard.sanitizeShort(device.inferenceSummary, 240)).append("`\n")
        }
        sb.append("- **Summary:** ").append(TelemetryPrivacyGuard.sanitizeShort(summary, 300)).append('\n')

        if (securityFlags.isNotEmpty()) {
            sb.append("\n### Security / Integrity Flags\n")
            securityFlags.forEach { flag ->
                sb.append("- `").append(TelemetryPrivacyGuard.sanitizeShort(flag, 96)).append("`\n")
            }
        }

        if (extraMetrics.isNotEmpty()) {
            sb.append("\n### Metrics\n")
            extraMetrics.forEach { (k, v) ->
                sb.append("- **").append(TelemetryPrivacyGuard.sanitizeShort(k, 48)).append(":** `")
                    .append(TelemetryPrivacyGuard.sanitizeShort(v, 180)).append("`\n")
            }
        }

        if (healthMatrix.isNotEmpty()) {
            sb.append("\n### Subsystem Health Matrix\n")
            healthMatrix.forEach { h ->
                sb.append("- **").append(h.subsystem.displayName).append("**: `").append(h.status.badge).append('`')
                if (h.activeBackend.isNotEmpty()) sb.append(" (").append(TelemetryPrivacyGuard.sanitizeShort(h.activeBackend, 48)).append(')')
                if (h.okCount > 0 || h.failCount > 0) sb.append(" ok=").append(h.okCount).append(" fail=").append(h.failCount)
                if (h.lastLatencyMs > 0L) sb.append(' ').append(h.lastLatencyMs).append("ms")
                if (h.lastErrorCode.isNotEmpty()) {
                    sb.append(" · err=`").append(TelemetryPrivacyGuard.sanitizeShort(h.lastErrorCode, 48)).append('`')
                }
                sb.append('\n')
            }
        }

        if (breadcrumbs.isNotEmpty()) {
            sb.append("\n### Recent Breadcrumbs (last ").append(breadcrumbs.takeLast(25).size).append(")\n```text\n")
            breadcrumbs.takeLast(25).forEach { b ->
                sb.append(b.formatCompact()).append('\n')
            }
            sb.append("```\n")
        }

        if (stackOrTrace.isNotBlank()) {
            sb.append("\n### Trace / Forensic Evidence\n```text\n")
            sb.append(TelemetryPrivacyGuard.sanitizeTrace(stackOrTrace, 6_000)).append("\n```\n")
        }

        sb.append("\n_Privacy: zero-PII telemetry (no chat text, prompts, replies, or document contents)._\n")
        return sb.toString()
    }
}
