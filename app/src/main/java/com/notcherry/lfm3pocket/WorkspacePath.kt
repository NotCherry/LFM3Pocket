package com.notcherry.lfm3pocket

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale

/**
 * Pure path validation and Markdown note helpers for the offline SAF workspace vault.
 * Enforces a strict relative-path jail: no absolute paths, no `..` traversal, no backslashes,
 * and no control characters.
 */
object WorkspacePath {
    const val MAX_DEPTH = 8
    const val MAX_SEGMENT_LENGTH = 120
    const val MAX_PATH_LENGTH = 512
    const val TRASH_DIR = ".hanami-trash"

    /**
     * Validates and splits a relative workspace path into clean path segments.
     * Empty or `"/"` / `"."` returns an empty list (workspace root) when `allowRoot` is true.
     *
     * @throws IllegalArgumentException if the path escapes the workspace jail or contains
     * unsafe chars
     */
    @JvmStatic
    fun parseSegments(rawPath: String?, allowRoot: Boolean): List<@JvmSuppressWildcards String> {
        if (rawPath == null) {
            if (allowRoot) return Collections.emptyList()
            throw IllegalArgumentException("path is required")
        }
        val trimmed = rawPath.trim { it <= ' ' }
        if (trimmed.isEmpty() || trimmed == "." || trimmed == "/") {
            if (allowRoot) return Collections.emptyList()
            throw IllegalArgumentException(
                "path must point to a file or folder inside the workspace",
            )
        }
        if (trimmed.length > MAX_PATH_LENGTH) {
            throw IllegalArgumentException("path is too long")
        }
        if (trimmed.startsWith("/") || trimmed.startsWith("\\") || trimmed.contains('\\')) {
            throw IllegalArgumentException("path must be relative and use '/' separators")
        }
        for (c in trimmed) {
            if (c.code == 0 || c.code < 0x20 || c.code == 0x7f) {
                throw IllegalArgumentException("path contains invalid control characters")
            }
        }
        val parts = trimmed.split('/')
        val segments = ArrayList<String>()
        for (part in parts) {
            if (part.isEmpty()) continue
            if (part == "." || part == "..") {
                throw IllegalArgumentException("path cannot contain '.' or '..' traversal segments")
            }
            if (part.contains(':')) {
                throw IllegalArgumentException("path segment cannot contain ':'")
            }
            if (part.length > MAX_SEGMENT_LENGTH) {
                throw IllegalArgumentException("path segment is too long")
            }
            segments.add(part)
        }
        if (segments.isEmpty()) {
            if (allowRoot) return Collections.emptyList()
            throw IllegalArgumentException("path must not be empty")
        }
        if (segments.size > MAX_DEPTH) {
            throw IllegalArgumentException("path nesting exceeds max depth (" + MAX_DEPTH + ")")
        }
        return Collections.unmodifiableList(segments)
    }

    /** Normalizes a relative path into canonical `a/b/c` form (or `""` for root). */
    @JvmStatic
    fun normalize(rawPath: String?, allowRoot: Boolean): String {
        val segments = parseSegments(rawPath, allowRoot)
        if (segments.isEmpty()) return ""
        return segments.joinToString("/")
    }

    /**
     * If a normalized relative path starts with the mounted workspace folder's own display name
     * (e.g. `"Documents"` or `"Documents/notes.md"` when `rootLabel` is
     * `"Documents"`), returns the stripped relative path (`""` or `"notes.md"`).
     * Returns `null` when `normalizedPath` does not start with `rootLabel`.
     */
    @JvmStatic
    fun stripLeadingRootLabel(normalizedPath: String?, rootLabel: String?): String? {
        if (normalizedPath == null || normalizedPath.isEmpty() || rootLabel == null) return null
        val label = rootLabel.trim { it <= ' ' }
        if (label.isEmpty() || label.contains('/') || label.contains('\\')) return null
        if (normalizedPath.equals(label, ignoreCase = true)) return ""
        if (normalizedPath.length > label.length &&
            normalizedPath.regionMatches(0, label, 0, label.length, ignoreCase = true) &&
            normalizedPath[label.length] == '/'
        ) {
            return normalizedPath.substring(label.length + 1)
        }
        return null
    }

    /** Converts a human note title into a safe `.md` filename. */
    @JvmStatic
    fun noteFilename(title: String?): String {
        if (title == null || title.trim { it <= ' ' }.isEmpty()) {
            throw IllegalArgumentException("title is required")
        }
        var trimmed = title.trim { it <= ' ' }
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.endsWith(".md")) {
            trimmed = trimmed.substring(0, trimmed.length - 3).trim { it <= ' ' }
        } else if (lower.endsWith(".markdown")) {
            trimmed = trimmed.substring(0, trimmed.length - 9).trim { it <= ' ' }
        }
        val sb = StringBuilder()
        var lastDash = false
        var i = 0
        while (i < trimmed.length && sb.length < 80) {
            val c = trimmed[i]
            if (Character.isLetterOrDigit(c)) {
                sb.append(c)
                lastDash = false
            } else if (c == ' ' || c == '-' || c == '_' || c == '.') {
                if (sb.length > 0 && !lastDash) {
                    sb.append('-')
                    lastDash = true
                }
            }
            i++
        }
        while (sb.length > 0 && sb[sb.length - 1] == '-') {
            sb.setLength(sb.length - 1)
        }
        val base = if (sb.length == 0) "note" else sb.toString()
        return base + ".md"
    }

    /**
     * Builds a clean Markdown note with optional YAML frontmatter when tags or title are
     * provided.
     */
    @JvmStatic
    fun formatMarkdownNote(
        title: String?,
        content: String?,
        tags: List<@JvmSuppressWildcards String?>?,
        now: ZonedDateTime?,
    ): String {
        val cleanTitle = title?.replace('\n', ' ')?.replace('\r', ' ')?.trim { it <= ' ' } ?: ""
        val body = content ?: ""
        val ts = now ?: ZonedDateTime.now()
        val out = StringBuilder()
        out.append("---\n")
        out.append("title: \"").append(escapeYaml(cleanTitle)).append("\"\n")
        out.append("created: ")
            .append(ts.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
            .append('\n')
        if (tags != null && tags.isNotEmpty()) {
            out.append("tags: [")
            var first = true
            for (tag in tags) {
                if (tag == null) continue
                val cleanTag = tag.replace('\n', ' ').replace('\r', ' ').replace(",", "")
                    .trim { it <= ' ' }
                if (cleanTag.isEmpty()) continue
                if (!first) out.append(", ")
                out.append('"').append(escapeYaml(cleanTag)).append('"')
                first = false
            }
            out.append("]\n")
        }
        out.append("---\n\n")
        if (!body.startsWith("# ") && cleanTitle.isNotEmpty()) {
            out.append("# ").append(cleanTitle).append("\n\n")
        }
        out.append(body)
        if (!body.endsWith("\n")) out.append('\n')
        return out.toString()
    }

    @JvmStatic
    fun parseTags(rawTags: String?): List<@JvmSuppressWildcards String> {
        if (rawTags == null || rawTags.trim { it <= ' ' }.isEmpty()) return Collections.emptyList()
        val parts = rawTags.split(Regex("[,;\\n]+"))
        val out = ArrayList<String>()
        for (part in parts) {
            var trimmed = part.trim { it <= ' ' }
            if (trimmed.startsWith("#")) trimmed = trimmed.substring(1).trim { it <= ' ' }
            if (trimmed.isNotEmpty() && out.size < 16) out.add(trimmed)
        }
        return Collections.unmodifiableList(out)
    }

    @JvmStatic
    fun isReadableTextExtension(filename: String?): Boolean {
        if (filename == null) return false
        val lower = filename.lowercase(Locale.ROOT)
        return lower.endsWith(".md") || lower.endsWith(".markdown") || lower.endsWith(".txt") ||
            lower.endsWith(".json") || lower.endsWith(".yaml") || lower.endsWith(".yml") ||
            lower.endsWith(".csv") || lower.endsWith(".xml") || lower.endsWith(".html") ||
            lower.endsWith(".htm") || lower.endsWith(".log") || lower.endsWith(".ini") ||
            lower.endsWith(".cfg") || lower.endsWith(".conf") || lower.endsWith(".toml") ||
            lower.endsWith(".java") || lower.endsWith(".kt") || lower.endsWith(".py") ||
            lower.endsWith(".js") || lower.endsWith(".ts") || lower.endsWith(".tsx") ||
            lower.endsWith(".c") || lower.endsWith(".cpp") || lower.endsWith(".h") ||
            lower.endsWith(".rs") || lower.endsWith(".go") || lower.endsWith(".sh") ||
            lower.endsWith(".sql") || lower.endsWith(".org") || lower.endsWith(".rst")
    }

    private fun escapeYaml(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")
}
