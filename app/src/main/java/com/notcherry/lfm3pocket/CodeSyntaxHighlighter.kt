@file:Suppress("ComplexCondition", "ReturnCount") // Bounded JSON & language alias guards.

package com.notcherry.lfm3pocket

import java.util.Locale

/** Pure-Kotlin offline syntax tokenizer, JSON pretty-printer, and tab normalizer. */
enum class SyntaxTokenKind {
    PLAIN,
    KEYWORD,
    STRING,
    NUMBER,
    COMMENT,
    TYPE,
    FUNCTION,
    ANNOTATION,
    DIFF_ADD,
    DIFF_REMOVE,
    DIFF_HUNK,
}

data class SyntaxSpan(
    val start: Int,
    val end: Int,
    val kind: SyntaxTokenKind,
)

object CodeSyntaxHighlighter {
    private const val MAX_HIGHLIGHT_CHARS = 40_000
    private const val MAX_JSON_PRETTY_CHARS = 32_768
    private val WHITESPACE_SPLIT = Regex("""\s+""")

    fun normalizeLanguage(raw: String): String {
        val firstToken =
            raw
                .trim()
                .split(WHITESPACE_SPLIT)
                .firstOrNull()
                .orEmpty()
        val cleaned = firstToken.substringBefore('{').substringBefore(':').lowercase(Locale.ROOT)
        if (cleaned.isEmpty()) return ""
        return CodeSyntaxTables.LANGUAGE_ALIASES[cleaned]
            ?: cleaned.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
    }

    fun normalizeTabs(
        code: String,
        spacesPerTab: Int = 2,
    ): String = if (code.contains('\t')) code.replace("\t", " ".repeat(spacesPerTab.coerceIn(1, 8))) else code

    fun isLikelyJson(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.length < 2 || trimmed.length > MAX_JSON_PRETTY_CHARS) return false
        val first = trimmed[0]
        val last = trimmed[trimmed.length - 1]
        if (!((first == '{' && last == '}') || (first == '[' && last == ']'))) return false
        var idx = 1
        while (idx < trimmed.length && trimmed[idx].isWhitespace()) idx++
        if (idx >= trimmed.length) return false
        if (!isValidJsonSecondChar(first, trimmed, idx)) return false
        return prettyPrintJson(trimmed) !== trimmed || trimmed == "{}" || trimmed == "[]"
    }

    private fun isValidJsonSecondChar(
        first: Char,
        trimmed: String,
        idx: Int,
    ): Boolean {
        val c = trimmed[idx]
        if (first == '{') return c == '"' || c == '}'
        return c in "\"{[-]" ||
            c.isDigit() ||
            trimmed.startsWith("true", idx) ||
            trimmed.startsWith("false", idx) ||
            trimmed.startsWith("null", idx)
    }

    fun prettyPrintJson(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_JSON_PRETTY_CHARS) return raw
        if (trimmed[0] != '{' && trimmed[0] != '[') return raw
        return try {
            JsonPrettyPrinter(trimmed).format() ?: raw
        } catch (_: Exception) {
            raw
        }
    }

    fun tokenize(
        code: String,
        language: String,
    ): List<SyntaxSpan> {
        if (code.isEmpty() || code.length > MAX_HIGHLIGHT_CHARS) return emptyList()
        return try {
            val lang = normalizeLanguage(language)
            val raw =
                when (lang) {
                    "Diff" -> tokenizeDiff(code)
                    "JSON" -> tokenizeJson(code)
                    "YAML", "TOML", "Config" -> tokenizeKeyValue(code, lang)
                    "HTML", "XML" -> tokenizeMarkup(code)
                    "CSS" -> tokenizeCss(code)
                    "SQL" -> tokenizeSql(code)
                    "Bash" -> tokenizeBash(code)
                    else -> GeneralTokenizer(code, lang).tokenize()
                }
            sanitizeSpans(raw, code.length)
        } catch (_: Exception) {
            emptyList()
        }
    }
}

private class JsonPrettyPrinter(
    private val s: String,
) {
    private val out = StringBuilder(s.length + 64)
    private var indent = 0
    private var depth = 0
    private var inString = false
    private var escaped = false
    private var sawNonWs = false

    fun format(): String? {
        var i = 0
        while (i < s.length) {
            i = step(i) ?: return null
        }
        return if (inString || depth != 0 || !sawNonWs) null else out.toString()
    }

    private fun step(i: Int): Int? {
        val c = s[i]
        if (inString) {
            out.append(c)
            when {
                escaped -> escaped = false
                c == '\\' -> escaped = true
                c == '"' -> inString = false
            }
            return i + 1
        }
        return handleOutsideString(c, i)
    }

    private fun handleOutsideString(
        c: Char,
        i: Int,
    ): Int? =
        when (c) {
            '"' -> {
                inString = true
                out.append(c)
                sawNonWs = true
                i + 1
            }
            '{', '[' -> openContainer(c, i)
            '}', ']' -> closeContainer(c, i)
            ',' -> {
                out.append(",\n")
                appendIndent()
                i + 1
            }
            ':' -> {
                out.append(": ")
                i + 1
            }
            ' ', '\t', '\r', '\n' -> i + 1
            else -> {
                out.append(c)
                sawNonWs = true
                i + 1
            }
        }?.let { it }

    private fun openContainer(
        c: Char,
        i: Int,
    ): Int {
        out.append(c)
        sawNonWs = true
        var j = i + 1
        while (j < s.length && s[j].isWhitespace()) j++
        val close = if (c == '{') '}' else ']'
        if (j < s.length && s[j] == close) {
            out.append(close)
            return j + 1
        }
        depth++
        indent++
        out.append('\n')
        appendIndent()
        return i + 1
    }

    private fun closeContainer(
        c: Char,
        i: Int,
    ): Int? {
        if (depth <= 0) return null
        depth--
        indent = (indent - 1).coerceAtLeast(0)
        out.append('\n')
        appendIndent()
        out.append(c)
        sawNonWs = true
        return i + 1
    }

    private fun appendIndent() {
        repeat(indent) { out.append("  ") }
    }
}
