package com.notcherry.lfm3pocket.telemetry

import com.notcherry.lfm3pocket.DiagnosticsReportBuilder
import java.util.Locale
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * Privacy-minimized redaction guard applied to every diagnostic field (ADR 0068).
 *
 * Redacts:
 * - Bearer tokens, API keys, passwords, auth headers, URL credentials & query secrets.
 * - Emails, formatted phone numbers, and unseparated 9-11 digit numeric IDs (e.g. phones, PESEL).
 * - Non-loopback IPv4 addresses and {@code content://} URIs.
 * - Absolute filesystem paths (including filenames with spaces and SD-card volumes
 *   {@code /storage/XXXX-XXXX/...}) replaced with {@code <redacted-path>} (keeping at most a
 *   known safe extension, never personal filenames).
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
    // Matches absolute paths including filenames with spaces up to line end or hard delimiters.
    private val ABS_PATH_PATTERN = Pattern.compile(
        "(?:/data/user/\\d+|/data/data|/storage/emulated/\\d+|/storage/[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}|/sdcard|/mnt/[^\\s/]+|/Users/[^\\s/]+|/home/[^\\s/]+|[A-Za-z]:\\\\[^\\r\\n\",;<>|\\)\\]]+)(?:[/\\\\][^\\r\\n\",;<>|\\)\\]]+)*",
    )
    private val IPV4_PATTERN = Pattern.compile(
        "\\b(?:(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\b",
    )
    private val FORMATTED_PHONE_PATTERN = Pattern.compile(
        "(?<!\\d)(?:\\+?\\d{1,3}[\\s.-]?)?(?:\\(\\d{2,4}\\)|\\d{2,4})[\\s.-]\\d{3,4}[\\s.-]\\d{3,4}(?!\\d)",
    )
    // Unseparated 9-11 digit runs (e.g. Polish 9-digit phones 600700800 or 11-digit PESEL).
    // Preserves explicit timestamp labels (ts=, timestamp=) while redacting barePhone=, pesel=, etc.
    private val BARE_NUMERIC_ID_PATTERN = Pattern.compile(
        "(?<!ts=)(?<!timestamp=)(?<![A-Za-z0-9_])\\+?\\d{9,11}(?!\\d)",
    )
    private val CONTENT_URI_PATTERN = Pattern.compile(
        "content://[^\\s\"'<>\\)\\]]+",
    )
    private val SAFE_EXTENSIONS = setOf(
        ".gguf", ".bin", ".onnx", ".cact", ".tstt", ".wav", ".mp3", ".m4a", ".ogg",
        ".pdf", ".txt", ".md", ".json", ".png", ".jpg", ".jpeg", ".webp",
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
        text = FORMATTED_PHONE_PATTERN.matcher(text).replaceAll("[REDACTED_PHONE]")
        text = BARE_NUMERIC_ID_PATTERN.matcher(text).replaceAll("[REDACTED_ID]")
        return stripUnsafeControlChars(text)
    }

    /** Returns only a safe, known file extension (e.g. {@code gguf}) — never a user filename. */
    @JvmStatic
    fun safeExtensionOnly(path: String?): String {
        if (path.isNullOrBlank()) return ""
        val trimmed = path.trim()
        val dot = trimmed.lastIndexOf('.')
        if (dot < 0 || dot + 1 >= trimmed.length) return ""
        val ext = trimmed.substring(dot).lowercase(Locale.ROOT)
        return if (ext in SAFE_EXTENSIONS) ext.removePrefix(".") else "file"
    }

    private fun redactAbsolutePaths(input: String): String {
        val matcher = ABS_PATH_PATTERN.matcher(input)
        val out = StringBuffer()
        while (matcher.find()) {
            val matched = matcher.group().trimEnd()
            val dot = matched.lastIndexOf('.')
            val slash = maxOf(matched.lastIndexOf('/'), matched.lastIndexOf('\\'))
            val ext = if (dot > slash && dot + 1 < matched.length) {
                matched.substring(dot).lowercase(Locale.ROOT)
            } else {
                ""
            }
            val replacement = if (ext in SAFE_EXTENSIONS) {
                "<redacted-path>$ext"
            } else {
                "<redacted-path>"
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement))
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
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement))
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
