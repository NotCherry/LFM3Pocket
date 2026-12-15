package com.notcherry.lfm3pocket

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.regex.Pattern

/**
 * Builds strictly sanitized, human-readable Markdown diagnostic reports and pre-filled GitHub
 * issue URLs without leaking user prompts, file contents, full filesystem paths, or tokens.
 */
object DiagnosticsReportBuilder {
    const val GITHUB_NEW_ISSUE_BASE = "https://github.com/NotCherry/LFM3Pocket/issues/new"
    private const val MAX_ISSUE_URL_BODY_CHARS = 4800
    private val BEARER_PATTERN: Pattern =
        Pattern.compile("(?i)(Bearer\\s+)[A-Za-z0-9._\\-+/=]{8,}")
    private val TOKEN_KV_PATTERN: Pattern =
        Pattern.compile("(?i)((?:token|api[_-]?key|authorization|secret|password)\"?\\s*[:=]\\s*\"?)[^\\s\",&]{6,}")

    class DeviceInfo(
        appVersion: String?,
        deviceModel: String?,
        androidSdk: Int,
        androidRelease: String?,
        pageSizeBytes: Int,
        supportedAbis: String?,
        cpuIsaSummary: String?,
        nativeBuildInfo: String?,
        modelBasename: String?,
        projectorLoaded: Boolean,
        inferenceSummary: String?,
        resources: DeviceResourceMonitor.Snapshot?,
    ) {
        @JvmField
        val appVersion: String = DiagnosticsReportBuilder.nonNull(appVersion)

        @JvmField
        val deviceModel: String = DiagnosticsReportBuilder.nonNull(deviceModel)

        @JvmField
        val androidSdk: Int = androidSdk

        @JvmField
        val androidRelease: String = DiagnosticsReportBuilder.nonNull(androidRelease)

        @JvmField
        val pageSizeBytes: Int = maxOf(0, pageSizeBytes)

        @JvmField
        val supportedAbis: String = DiagnosticsReportBuilder.nonNull(supportedAbis)

        @JvmField
        val cpuIsaSummary: String = DiagnosticsReportBuilder.nonNull(cpuIsaSummary)

        @JvmField
        val nativeBuildInfo: String = DiagnosticsReportBuilder.nonNull(nativeBuildInfo)

        @JvmField
        val modelBasename: String = DiagnosticsReportBuilder.basenameOnly(modelBasename)

        @JvmField
        val projectorLoaded: Boolean = projectorLoaded

        @JvmField
        val inferenceSummary: String = DiagnosticsReportBuilder.nonNull(inferenceSummary)

        @JvmField
        val resources: DeviceResourceMonitor.Snapshot = resources
            ?: DeviceResourceMonitor.Snapshot(0, 0, 0, false, "unknown")

        constructor(
            appVersion: String?,
            deviceModel: String?,
            androidSdk: Int,
            supportedAbis: String?,
            nativeBuildInfo: String?,
            modelBasename: String?,
            projectorLoaded: Boolean,
            inferenceSummary: String?,
            resources: DeviceResourceMonitor.Snapshot?,
        ) : this(
            appVersion, deviceModel, androidSdk, "", 0, supportedAbis, "",
            nativeBuildInfo, modelBasename, projectorLoaded, inferenceSummary, resources,
        )

        constructor(
            appVersion: String?,
            deviceModel: String?,
            androidSdk: Int,
            androidRelease: String?,
            pageSizeBytes: Int,
            supportedAbis: String?,
            nativeBuildInfo: String?,
            modelBasename: String?,
            projectorLoaded: Boolean,
            inferenceSummary: String?,
            resources: DeviceResourceMonitor.Snapshot?,
        ) : this(
            appVersion, deviceModel, androidSdk, androidRelease, pageSizeBytes, supportedAbis, "",
            nativeBuildInfo, modelBasename, projectorLoaded, inferenceSummary, resources,
        )
    }

    /** Builds the full sanitized Markdown diagnostics report (safe for GitHub Issues / Paste / Share). */
    @JvmStatic
    fun buildMarkdown(
        info: DeviceInfo?,
        processingLines: List<@JvmSuppressWildcards String?>?,
        localDiagnosticsNdjson: String?,
        crashLog: String?,
    ): String {
        val out = StringBuilder(2048)
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")

        out.append("## Hanami On-Device Diagnostics Report\n")
        out.append("- **Generated (UTC):** ").append(fmt.format(Date())).append('\n')
        out.append("- **Privacy:** Sanitized automatically (no chat messages, document contents, or tokens).\n\n")

        if (info != null) {
            out.append("### Environment\n")
            out.append("- **App version:** ").append(safeOr(info.appVersion, "unknown")).append('\n')
            out.append("- **Device:** ").append(safeOr(info.deviceModel, "unknown"))
            if (!info.androidRelease.trim { it <= ' ' }.isEmpty()) {
                out.append(" (Android ").append(info.androidRelease.trim { it <= ' ' })
                    .append(", SDK ").append(info.androidSdk).append(")\n")
            } else {
                out.append(" (Android SDK ").append(info.androidSdk).append(")\n")
            }
            out.append("- **ABIs:** ").append(safeOr(info.supportedAbis, "unknown")).append('\n')
            if (!info.cpuIsaSummary.isEmpty()) {
                out.append("- **CPU ISA:** ").append(redactSecrets(info.cpuIsaSummary)).append('\n')
            }
            if (info.pageSizeBytes > 0) {
                out.append("- **Page size:** ").append(info.pageSizeBytes / 1024).append(" KB\n")
            }
            out.append("- **RAM:** ").append(info.resources.availRamMb).append(" MB free / ")
                .append(info.resources.totalRamMb).append(" MB total (app RSS ")
                .append(info.resources.appRssMb).append(" MB, lowMemory=")
                .append(info.resources.lowMemory).append(")\n")
            out.append("- **Thermal:** ").append(info.resources.thermalState).append('\n')
            out.append("- **Model:** ").append(safeOr(info.modelBasename, "none"))
                .append(" (projector=").append(if (info.projectorLoaded) "loaded" else "none").append(")\n")
            out.append("- **Inference limits:** ").append(safeOr(info.inferenceSummary, "default")).append('\n')
            if (!info.nativeBuildInfo.isEmpty()) {
                out.append("- **Native build:** `").append(redactSecrets(info.nativeBuildInfo)).append("`\n")
            }
            out.append('\n')
        }

        out.append("### Recent Processing Trace\n")
        if (processingLines == null || processingLines.isEmpty()) {
            out.append("_No processing phases recorded yet in this session._\n\n")
        } else {
            out.append("```text\n")
            for (line in processingLines) {
                out.append(redactSecrets(line)).append('\n')
            }
            out.append("```\n\n")
        }

        val ndjson = if (localDiagnosticsNdjson == null) "" else localDiagnosticsNdjson.trim { it <= ' ' }
        if (!ndjson.isEmpty()) {
            out.append("### Local Diagnostics Events (NDJSON)\n```json\n")
            out.append(redactSecrets(tail(ndjson, 3500))).append("\n```\n\n")
        }

        val crash = if (crashLog == null) "" else crashLog.trim { it <= ' ' }
        out.append("### Crash / Process Exit Evidence\n")
        if (crash.isEmpty()) {
            out.append("_No crash or process-exit logs recorded._\n")
        } else {
            out.append("```text\n")
            out.append(redactSecrets(tail(crash, 4000))).append("\n```\n")
        }
        return out.toString()
    }

    /**
     * Builds a zero-cost, zero-token pre-filled GitHub Issue URL.
     * If [pasteUrl] is provided, includes the link cleanly instead of truncating large traces.
     */
    @JvmStatic
    fun buildGitHubIssueUrl(suggestedTitle: String?, fullMarkdownReport: String?, pasteUrl: String?): String {
        val title = if (suggestedTitle == null || suggestedTitle.trim { it <= ' ' }.isEmpty()) {
            "Bug report: on-device processing / performance issue"
        } else {
            suggestedTitle.trim { it <= ' ' }
        }
        val body = StringBuilder()
        body.append(
            "### What happened\n<!-- Describe what you did (e.g. attached a 4 MB PDF, asked a question) -->\n\n",
        )
        if (pasteUrl != null && !pasteUrl.trim { it <= ' ' }.isEmpty()) {
            body.append("### Full Sanitized Diagnostics Log\n")
                .append(pasteUrl.trim { it <= ' ' }).append("\n\n")
        }
        val sanitized = redactSecrets(if (fullMarkdownReport == null) "" else fullMarkdownReport)
        val budget = maxOf(600, MAX_ISSUE_URL_BODY_CHARS - body.length)
        if (sanitized.length > budget) {
            body.append(sanitized.substring(0, budget))
                .append(
                    "\n\n_(Truncated for URL length — full report was copied to clipboard; " +
                        "paste below if needed.)_",
                )
        } else {
            body.append(sanitized)
        }
        return GITHUB_NEW_ISSUE_BASE +
            "?title=" + urlEncode(title) +
            "&body=" + urlEncode(body.toString())
    }

    /** Strips any accidental Bearer tokens or key/value secrets before export or upload. */
    @JvmStatic
    fun redactSecrets(raw: String?): String {
        if (raw == null || raw.isEmpty()) return ""
        var cleaned = BEARER_PATTERN.matcher(raw).replaceAll("$1[REDACTED]")
        cleaned = TOKEN_KV_PATTERN.matcher(cleaned).replaceAll("$1[REDACTED]")
        return cleaned
    }

    @JvmStatic
    internal fun basenameOnly(path: String?): String {
        if (path == null || path.trim { it <= ' ' }.isEmpty()) return ""
        val trimmed = path.trim { it <= ' ' }
        val slash = maxOf(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'))
        return if (slash >= 0 && slash + 1 < trimmed.length) trimmed.substring(slash + 1) else trimmed
    }

    private fun tail(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        return "…(truncated)\n" + text.substring(text.length - maxChars)
    }

    private fun safeOr(value: String?, fallback: String): String {
        return if (value == null || value.trim { it <= ' ' }.isEmpty()) fallback else value.trim { it <= ' ' }
    }

    private fun nonNull(value: String?): String {
        return value ?: ""
    }

    private fun urlEncode(s: String): String {
        return try {
            URLEncoder.encode(s, StandardCharsets.UTF_8.name())
        } catch (_: Exception) {
            ""
        }
    }
}
