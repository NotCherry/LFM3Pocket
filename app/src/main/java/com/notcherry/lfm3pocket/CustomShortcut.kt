package com.notcherry.lfm3pocket

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.regex.Pattern

/**
 * User-defined offline local Intent / URI shortcut (e.g. `obsidian://new?name={{title}}&content={{content}}`,
 * `geo:0,0?q={{query}}`, Tasker/MacroDroid deep links).
 */
class CustomShortcut(
    id: String?,
    label: String?,
    description: String?,
    uriTemplate: String?,
    packageName: String?,
) {
    @JvmField val id: String

    @JvmField val label: String

    @JvmField val description: String

    @JvmField val uriTemplate: String

    @JvmField val packageName: String

    @JvmField val placeholders: List<String>

    init {
        val cleanId = sanitizeId(id)
        require(cleanId.isNotEmpty()) { "Shortcut id must contain letters or digits" }
        val cleanUri = uriTemplate?.trim { it <= ' ' } ?: ""
        validateUriTemplate(cleanUri)
        val cleanPkg = packageName?.trim { it <= ' ' } ?: ""
        require(
            cleanPkg.isEmpty() ||
                cleanPkg.matches(Regex("(?:[A-Za-z][A-Za-z0-9_]*\\.)+[A-Za-z][A-Za-z0-9_]*")),
        ) { "Invalid Android package name: $cleanPkg" }
        this.id = cleanId
        this.label = label?.trim { it <= ' ' }?.takeIf { it.isNotEmpty() } ?: cleanId
        this.description = description?.trim { it <= ' ' }?.takeIf { it.isNotEmpty() } ?: this.label
        this.uriTemplate = cleanUri
        this.packageName = cleanPkg
        this.placeholders = extractPlaceholders(cleanUri)
    }

    /** Wire tool name exposed to LFM3 (e.g. `shortcut.obsidian_note`). */
    fun wireName(): String = "shortcut.$id"

    /** Renders the URI template with URL-encoded parameter values. */
    fun renderUri(arguments: Map<String, Any?>?): String {
        var rendered = uriTemplate
        for (key in placeholders) {
            val raw = arguments?.get(key)
                ?: throw IllegalArgumentException("Missing required shortcut parameter: $key")
            val value = raw.toString()
            require('\u0000' !in value) { "Invalid null char in $key" }
            rendered = rendered.replace("{{$key}}", urlEncode(value))
        }
        validateUriTemplate(rendered)
        return rendered
    }

    /** Builds a deferred [LfmToolCatalog.ToolSpec] for LFM3 `search_tools` discovery. */
    fun toToolSpec(): LfmToolCatalog.ToolSpec {
        val props = StringBuilder()
        val req = StringBuilder()
        for ((i, key) in placeholders.withIndex()) {
            if (i > 0) {
                props.append(',')
                req.append(',')
            }
            props.append('"').append(escapeJson(key)).append("\":{\"type\":\"string\"}")
            req.append('"').append(escapeJson(key)).append('"')
        }
        val schema = "{\"name\":\"" + escapeJson(wireName()) +
            "\",\"defer_loading\":true,\"description\":\"" + escapeJson(description) +
            "\",\"parameters\":{\"type\":\"object\",\"properties\":{" + props +
            "},\"required\":[" + req + "]}}"
        val keywords = ("$id $label $description shortcut app deep link skrot $packageName")
            .lowercase(Locale.ROOT)
        return LfmToolCatalog.ToolSpec(wireName(), schema, placeholders, keywords, true) { true }
    }

    companion object {
        private val PLACEHOLDER: Pattern = Pattern.compile("\\{\\{([a-zA-Z_][a-zA-Z0-9_]{0,31})\\}\\}")
        private val SCHEME: Pattern = Pattern.compile("^([a-zA-Z][a-zA-Z0-9+.-]{1,31}):")
        private val BLOCKED_SCHEMES: Set<String> =
            linkedSetOf("javascript", "file", "content", "intent", "data", "blob")

        @JvmStatic
        fun sanitizeId(raw: String?): String {
            if (raw == null) return ""
            val sb = StringBuilder()
            val lower = raw.trim { it <= ' ' }.lowercase(Locale.ROOT)
            var i = 0
            while (i < lower.length && sb.length < 40) {
                val c = lower[i]
                if (c in 'a'..'z' || c in '0'..'9' || c == '_') {
                    sb.append(c)
                } else if (c == ' ' || c == '-' || c == '.') {
                    if (sb.isNotEmpty() && sb[sb.length - 1] != '_') sb.append('_')
                }
                i++
            }
            while (sb.isNotEmpty() && sb[sb.length - 1] == '_') sb.setLength(sb.length - 1)
            return sb.toString()
        }

        @JvmStatic
        fun validateUriTemplate(uri: String?) {
            require(!uri.isNullOrEmpty() && uri.length <= 1000) {
                "URI template must be 1..1000 characters"
            }
            require(uri.none { it < ' ' || it == '\u007f' }) {
                "URI template contains control characters"
            }
            val m = SCHEME.matcher(uri)
            require(m.find()) {
                "URI template must start with a valid scheme like obsidian:// or geo:"
            }
            val scheme = m.group(1).lowercase(Locale.ROOT)
            require(scheme !in BLOCKED_SCHEMES) {
                "URI scheme '$scheme' is not allowed for shortcuts"
            }
        }

        @JvmStatic
        fun extractPlaceholders(template: String?): List<String> {
            if (template.isNullOrEmpty()) return emptyList()
            val found = LinkedHashSet<String>()
            val m = PLACEHOLDER.matcher(template)
            while (m.find() && found.size < 12) {
                found.add(m.group(1))
            }
            return Collections.unmodifiableList(ArrayList(found))
        }

        private fun urlEncode(value: String): String =
            try {
                URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
            } catch (e: Exception) {
                value
            }

        @JvmStatic
        fun escapeJson(s: String?): String {
            if (s == null) return ""
            val out = StringBuilder(s.length + 8)
            for (c in s) {
                when (c) {
                    '"' -> out.append("\\\"")
                    '\\' -> out.append("\\\\")
                    '\n' -> out.append("\\n")
                    '\r' -> out.append("\\r")
                    '\t' -> out.append("\\t")
                    else ->
                        if (c < ' ') {
                            out.append(String.format(Locale.ROOT, "\\u%04x", c.code))
                        } else {
                            out.append(c)
                        }
                }
            }
            return out.toString()
        }
    }
}

