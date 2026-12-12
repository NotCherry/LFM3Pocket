package com.notcherry.lfm3pocket.telemetry

import com.notcherry.lfm3pocket.DiagnosticsReportBuilder
import java.util.regex.Pattern

/**
 * Defense-in-depth zero-PII sanitizer applied to every telemetry field before disk persistence
 * or network transmission (ADR 0067).
 *
 * Guarantees:
 * - Redacts Bearer tokens, API keys, passwords, auth headers, and URL query secrets.
 * - Redacts emails, phone-like digit sequences, and non-loopback IPv4 addresses.
 * - Collapses absolute Android/Unix/Windows filesystem paths to basenames so usernames and
 *   folder structures cannot leak.
 * - Enforces hard length caps and control-character stripping.
 */
object TelemetryPrivacyGuard {
    private val EMAIL_PATTERN = Pattern.compile(
        "[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}",
    )
    private val URL_QUERY_SECRET_PATTERN = Pattern.compile(
        "(?i)([?&](?:token|key|api[_-]?key|auth|secret|password|sig|signature|session)=)[^&\\s\"'<>]+",
    )
    private val URL_CREDENTIALS_PATTERN = Pattern.compile(
        "(https?://)[^/\\s@]+@",
    )
    private val ABS_ANDROID_PATH_PATTERN = Pattern.compile(
        "(?:/data/user/\\d+|/data/data|/storage/emulated/\\d+|/sdcard|/mnt/[^\\s/]+|/Users/[^\\s/]+|/home/[^\\s/]+)(?:/[^\\s:,;\"'<>\\)\\]]+)*",
    )
    private val IPV4_PATTERN = Pattern.compile(
        "\\b(?:(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\b",
    )
    private val PHONE_PATTERN = Pattern.compile(
        "(?<!\\d)(?:\\+?\\d{1,3}[\\s.-]?)?(?:\\(\\d{2,4}\\)|\\d{2,4})[\\s.-]\\d{3,4}[\\s.-]\\d{3,4}(?!\\d)",
    )
    private val CONTENT_URI_PATTERN = Pattern.compile(
        "content://[^\\s\"'<>\\)\\]]+",
    )

    @JvmStatic
    fun sanitizeShort(raw: String?, maxChars: Int): String {
        if (raw.isNullOrEmpty()) return ""
        val cleaned = sanitizeText(raw)
            .replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
        return if (cleaned.length <= maxChars) cleaned else cleaned.substring(0, maxChars) + "…"
    }

    @JvmStatic
    fun sanitizeTrace(raw: String?, maxChars: Int = 6_000): String {
        if (raw.isNullOrEmpty()) return ""
        val cleaned = sanitizeText(raw).trim()
        return if (cleaned.length <= maxChars) {
            cleaned
        } else {
            cleaned.substring(0, maxChars) + "\n…(truncated)"
        }
    }

    @JvmStatic
    fun sanitizeText(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var text = DiagnosticsReportBuilder.redactSecrets(raw)
        text = URL_CREDENTIALS_PATTERN.matcher(text).replaceAll("$1[REDACTED]@")
        text = URL_QUERY_SECRET_PATTERN.matcher(text).replaceAll("$1[REDACTED]")
        text = CONTENT_URI_PATTERN.matcher(text).replaceAll("content://[REDACTED_URI]")
        text = EMAIL_PATTERN.matcher(text).replaceAll("[REDACTED_EMAIL]")
        text = redactAbsolutePaths(text)
        text = redactNonLoopbackIpv4(text)
        text = PHONE_PATTERN.matcher(text).replaceAll("[REDACTED_PHONE]")
        return stripUnsafeControlChars(text)
    }

    @JvmStatic
    fun basenameOnly(path: String?): String {
        if (path.isNullOrBlank()) return ""
        val trimmed = path.trim()
        val slash = maxOf(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'))
        val base = if (slash >= 0 && slash + 1 < trimmed.length) trimmed.substring(slash + 1) else trimmed
        return sanitizeShort(base, 80)
    }

    private fun redactAbsolutePaths(input: String): String {
        val matcher = ABS_ANDROID_PATH_PATTERN.matcher(input)
        val out = StringBuffer()
        while (matcher.find()) {
            val matched = matcher.group()
            val slash = matched.lastIndexOf('/')
            val base = if (slash >= 0 && slash + 1 < matched.length) matched.substring(slash + 1) else ""
            val replacement = if (base.isNotEmpty() && !base.contains("@")) {
                "<path>/$base"
            } else {
                "<redacted-path>"
            }
            matcher.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(replacement))
        }
        matcher.appendTail(out)
        return out.toString()
    }

    private fun redactNonLoopbackIpv4(input: String): String {
        val matcher = IPV4_PATTERN.matcher(input)
        val out = StringBuffer()
        while (matcher.find()) {
            val ip = matcher.group()
            val replacement = if (ip == "127.0.0.1" || ip == "0.0.0.0") ip else "[REDACTED_IP]"
            matcher.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(replacement))
        }
        matcher.appendTail(out)
        return out.toString()
    }

    private fun stripUnsafeControlChars(input: String): String {
        val sb = StringBuilder(input.length)
        for (i in input.indices) {
            val c = input[i]
            if (c == '\n' || c == '\t' || (c.code >= 0x20 && c.code != 0x7f)) {
                sb.append(c)
            }
        }
        return sb.toString()
    }
}
