@file:Suppress(
    "CyclomaticComplexMethod",
    "ComplexCondition",
    "LongParameterList",
    "MaxLineLength",
    "ReturnCount",
    "TooManyFunctions",
) // Multi-language O(N) syntax tokenizers.

package com.notcherry.lfm3pocket

import java.util.Locale

/** Language-specific O(N) tokenizers used by [CodeSyntaxHighlighter]. */
internal fun tokenizeDiff(code: String): List<SyntaxSpan> {
    val out = mutableListOf<SyntaxSpan>()
    var start = 0
    while (start < code.length) {
        val nl = code.indexOf('\n', start)
        val end = if (nl >= 0) nl else code.length
        if (end > start) {
            diffLineKind(code, start)?.let { out.add(SyntaxSpan(start, end, it)) }
        }
        start = if (nl >= 0) nl + 1 else code.length
    }
    return out
}

private fun diffLineKind(
    code: String,
    start: Int,
): SyntaxTokenKind? =
    when {
        code.startsWith("@@", start) -> SyntaxTokenKind.DIFF_HUNK
        code.startsWith("+++", start) ||
            code.startsWith("---", start) ||
            code.startsWith("diff ", start) ||
            code.startsWith("index ", start) -> SyntaxTokenKind.ANNOTATION
        code[start] == '+' -> SyntaxTokenKind.DIFF_ADD
        code[start] == '-' -> SyntaxTokenKind.DIFF_REMOVE
        else -> null
    }

internal fun tokenizeJson(code: String): List<SyntaxSpan> {
    val out = mutableListOf<SyntaxSpan>()
    var i = 0
    while (i < code.length) {
        i = jsonStep(code, i, out)
    }
    return out
}

private fun jsonStep(
    code: String,
    i: Int,
    out: MutableList<SyntaxSpan>,
): Int {
    val c = code[i]
    return when {
        c == '/' && code.getOrNull(i + 1) == '/' -> emitLineComment(code, i, out)
        c == '/' && code.getOrNull(i + 1) == '*' -> emitBlockComment(code, i, out)
        c == '"' -> emitJsonString(code, i, out)
        (c == '-' && code.getOrNull(i + 1)?.isDigit() == true) || c.isDigit() -> {
            val end = scanNumber(code, if (c == '-') i + 1 else i)
            out.add(SyntaxSpan(i, end, SyntaxTokenKind.NUMBER))
            end
        }
        c.isLetter() -> {
            val end = scanWord(code, i)
            if (code.substring(i, end) in JSON_LITERALS) out.add(SyntaxSpan(i, end, SyntaxTokenKind.KEYWORD))
            end
        }
        else -> i + 1
    }
}

private fun emitJsonString(
    code: String,
    i: Int,
    out: MutableList<SyntaxSpan>,
): Int {
    val end = scanQuoted(code, i, '"', multiline = false)
    var j = end
    while (j < code.length && (code[j] == ' ' || code[j] == '\t')) j++
    val kind = if (code.getOrNull(j) == ':') SyntaxTokenKind.TYPE else SyntaxTokenKind.STRING
    out.add(SyntaxSpan(i, end, kind))
    return end
}

internal fun tokenizeKeyValue(
    code: String,
    lang: String,
): List<SyntaxSpan> {
    val out = mutableListOf<SyntaxSpan>()
    var lineStart = 0
    while (lineStart < code.length) {
        val nl = code.indexOf('\n', lineStart)
        val lineEnd = if (nl >= 0) nl else code.length
        tokenizeKeyValueLine(code, lineStart, lineEnd, lang, out)
        lineStart = if (nl >= 0) nl + 1 else code.length
    }
    return out
}

private fun tokenizeKeyValueLine(
    code: String,
    lineStart: Int,
    lineEnd: Int,
    lang: String,
    out: MutableList<SyntaxSpan>,
) {
    var i = lineStart
    while (i < lineEnd && (code[i] == ' ' || code[i] == '\t')) i++
    if (i >= lineEnd) return
    val c = code[i]
    if (c == '#' || (lang == "Config" && c == ';')) {
        out.add(SyntaxSpan(i, lineEnd, SyntaxTokenKind.COMMENT))
        return
    }
    if (c == '[' && (lang == "TOML" || lang == "Config")) {
        val close = code.indexOf(']', i + 1)
        val end = if (close in (i + 1)..lineEnd) close + 1 else lineEnd
        out.add(SyntaxSpan(i, end, SyntaxTokenKind.ANNOTATION))
        if (end < lineEnd) tokenizeInlineValue(code, end, lineEnd, out)
        return
    }
    if (lang == "YAML" && c == '-' && (i + 1 == lineEnd || code[i + 1] == ' ')) {
        i++
        while (i < lineEnd && code[i] == ' ') i++
    }
    val sep = if (lang == "YAML") ':' else '='
    val keyEnd = findUnquotedSep(code, i, lineEnd, sep)
    if (keyEnd > i) {
        var kTrim = keyEnd
        while (kTrim > i && (code[kTrim - 1] == ' ' || code[kTrim - 1] == '\t')) kTrim--
        if (kTrim > i) out.add(SyntaxSpan(i, kTrim, SyntaxTokenKind.TYPE))
        tokenizeInlineValue(code, keyEnd + 1, lineEnd, out)
    } else {
        tokenizeInlineValue(code, i, lineEnd, out)
    }
}

private fun findUnquotedSep(
    code: String,
    start: Int,
    end: Int,
    sep: Char,
): Int {
    var i = start
    var quote: Char? = null
    while (i < end) {
        val c = code[i]
        if (quote != null) {
            if (c == '\\') {
                i += 2
                continue
            }
            if (c == quote) quote = null
        } else if (c == '"' || c == '\'') {
            quote = c
        } else if (c == '#') {
            return -1
        } else if (c == sep && (sep != ':' || i + 1 == end || code[i + 1] == ' ' || code[i + 1] == '\t')) {
            return i
        }
        i++
    }
    return -1
}

private fun tokenizeInlineValue(
    code: String,
    start: Int,
    end: Int,
    out: MutableList<SyntaxSpan>,
) {
    var i = start
    while (i < end) {
        val c = code[i]
        when {
            c == '#' && (i == start || code[i - 1].isWhitespace()) -> {
                out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
                return
            }
            c == '"' || c == '\'' -> {
                val strEnd = scanQuoted(code, i, c, multiline = false).coerceAtMost(end)
                out.add(SyntaxSpan(i, strEnd, SyntaxTokenKind.STRING))
                i = strEnd
            }
            c.isDigit() && (i == start || !code[i - 1].isLetterOrDigit()) -> {
                val numEnd = scanNumber(code, i).coerceAtMost(end)
                out.add(SyntaxSpan(i, numEnd, SyntaxTokenKind.NUMBER))
                i = numEnd
            }
            c.isLetter() -> {
                val wordEnd = scanWord(code, i).coerceAtMost(end)
                if (code.substring(i, wordEnd).lowercase(Locale.ROOT) in YAML_LITERALS) {
                    out.add(SyntaxSpan(i, wordEnd, SyntaxTokenKind.KEYWORD))
                }
                i = wordEnd
            }
            else -> i++
        }
    }
}

internal fun tokenizeMarkup(code: String): List<SyntaxSpan> {
    val out = mutableListOf<SyntaxSpan>()
    var i = 0
    while (i < code.length) {
        i =
            when {
                code.startsWith("<!--", i) -> emitUntil(code, i, "-->", 4, SyntaxTokenKind.COMMENT, out)
                code.startsWith("<!", i) || code.startsWith("<?", i) -> emitUntil(code, i, ">", 2, SyntaxTokenKind.ANNOTATION, out)
                code[i] == '<' && isTagStart(code, i) -> emitMarkupTag(code, i, out)
                code[i] == '&' -> emitMarkupEntity(code, i, out)
                else -> i + 1
            }
    }
    return out
}

private fun isTagStart(
    code: String,
    i: Int,
): Boolean {
    val next = code.getOrNull(i + 1) ?: return false
    return next.isLetter() || next == '/'
}

private fun emitMarkupTag(
    code: String,
    start: Int,
    out: MutableList<SyntaxSpan>,
): Int {
    val nameStart = if (code[start + 1] == '/') start + 2 else start + 1
    var i = nameStart
    while (i < code.length && (code[i].isLetterOrDigit() || code[i] in "-:_")) i++
    if (i > nameStart) out.add(SyntaxSpan(start, i, SyntaxTokenKind.KEYWORD))
    while (i < code.length && code[i] != '>') {
        i = emitTagAttrStep(code, i, out)
        if (i < code.length && code.startsWith("/>", i - 2)) return i
    }
    if (i < code.length && code[i] == '>') {
        out.add(SyntaxSpan(i, i + 1, SyntaxTokenKind.KEYWORD))
        i++
    }
    return i
}

private fun emitTagAttrStep(
    code: String,
    i: Int,
    out: MutableList<SyntaxSpan>,
): Int {
    val c = code[i]
    return when {
        c == '"' || c == '\'' -> scanQuoted(code, i, c, multiline = true).also { out.add(SyntaxSpan(i, it, SyntaxTokenKind.STRING)) }
        c.isLetter() || c == ':' || c == '_' -> {
            var end = i
            while (end < code.length && (code[end].isLetterOrDigit() || code[end] in "-:_.")) end++
            out.add(SyntaxSpan(i, end, SyntaxTokenKind.TYPE))
            end
        }
        code.startsWith("/>", i) -> {
            out.add(SyntaxSpan(i, i + 2, SyntaxTokenKind.KEYWORD))
            i + 2
        }
        else -> i + 1
    }
}

private fun emitMarkupEntity(
    code: String,
    i: Int,
    out: MutableList<SyntaxSpan>,
): Int {
    val semi = code.indexOf(';', i + 1)
    if (semi in (i + 2)..(i + 12) && code.substring(i + 1, semi).all { it.isLetterOrDigit() || it == '#' }) {
        out.add(SyntaxSpan(i, semi + 1, SyntaxTokenKind.ANNOTATION))
        return semi + 1
    }
    return i + 1
}

internal fun tokenizeCss(code: String): List<SyntaxSpan> {
    val out = mutableListOf<SyntaxSpan>()
    var i = 0
    while (i < code.length) {
        val c = code[i]
        i =
            when {
                c == '/' && code.getOrNull(i + 1) == '*' -> emitBlockComment(code, i, out)
                c == '"' || c == '\'' -> scanQuoted(code, i, c, false).also { out.add(SyntaxSpan(i, it, SyntaxTokenKind.STRING)) }
                c == '@' -> scanWord(code, i + 1).also { out.add(SyntaxSpan(i, it, SyntaxTokenKind.KEYWORD)) }
                c == '#' && code.getOrNull(i + 1)?.isLetterOrDigit() == true -> emitCssHash(code, i, out)
                c.isDigit() -> emitCssNumber(code, i, out)
                c.isLetter() || c == '-' -> emitCssIdent(code, i, out)
                else -> i + 1
            }
    }
    return out
}

private fun emitCssHash(
    code: String,
    i: Int,
    out: MutableList<SyntaxSpan>,
): Int {
    var j = i + 1
    while (j < code.length && (code[j].isLetterOrDigit() || code[j] == '-' || code[j] == '_')) j++
    val hex = code.substring(i + 1, j)
    val isColor = hex.length in setOf(3, 4, 6, 8) && hex.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
    out.add(SyntaxSpan(i, j, if (isColor) SyntaxTokenKind.NUMBER else SyntaxTokenKind.TYPE))
    return j
}

private fun emitCssNumber(
    code: String,
    i: Int,
    out: MutableList<SyntaxSpan>,
): Int {
    var end = scanNumber(code, i)
    while (end < code.length && (code[end].isLetter() || code[end] == '%')) end++
    out.add(SyntaxSpan(i, end, SyntaxTokenKind.NUMBER))
    return end
}

private fun emitCssIdent(
    code: String,
    i: Int,
    out: MutableList<SyntaxSpan>,
): Int {
    var end = i
    while (end < code.length && (code[end].isLetterOrDigit() || code[end] == '-' || code[end] == '_')) end++
    var j = end
    while (j < code.length && code[j] == ' ') j++
    if (code.getOrNull(j) == ':' && code.getOrNull(j + 1) != ':') {
        out.add(SyntaxSpan(i, end, SyntaxTokenKind.TYPE))
    } else if (code.getOrNull(j) == '(') {
        out.add(SyntaxSpan(i, end, SyntaxTokenKind.FUNCTION))
    }
    return end
}

internal fun tokenizeSql(code: String): List<SyntaxSpan> {
    val out = mutableListOf<SyntaxSpan>()
    val keywords = CodeSyntaxTables.KEYWORDS_BY_LANG["SQL"].orEmpty()
    var i = 0
    while (i < code.length) {
        val c = code[i]
        i =
            when {
                c == '-' && code.getOrNull(i + 1) == '-' -> emitLineComment(code, i, out)
                c == '/' && code.getOrNull(i + 1) == '*' -> emitBlockComment(code, i, out)
                c == '\'' || c == '"' -> scanQuoted(code, i, c, true).also { out.add(SyntaxSpan(i, it, SyntaxTokenKind.STRING)) }
                c.isDigit() -> scanNumber(code, i).also { out.add(SyntaxSpan(i, it, SyntaxTokenKind.NUMBER)) }
                c.isLetter() || c == '_' -> emitSqlWord(code, i, keywords, out)
                else -> i + 1
            }
    }
    return out
}

private fun emitSqlWord(
    code: String,
    i: Int,
    keywords: Set<String>,
    out: MutableList<SyntaxSpan>,
): Int {
    val end = scanWord(code, i)
    when {
        code.substring(i, end).lowercase(Locale.ROOT) in keywords -> out.add(SyntaxSpan(i, end, SyntaxTokenKind.KEYWORD))
        lookaheadParen(code, end) -> out.add(SyntaxSpan(i, end, SyntaxTokenKind.FUNCTION))
    }
    return end
}

internal fun tokenizeBash(code: String): List<SyntaxSpan> {
    val out = mutableListOf<SyntaxSpan>()
    val keywords = CodeSyntaxTables.KEYWORDS_BY_LANG["Bash"].orEmpty()
    var i = 0
    while (i < code.length) {
        i = bashStep(code, i, keywords, out)
    }
    return out
}

private fun bashStep(
    code: String,
    i: Int,
    keywords: Set<String>,
    out: MutableList<SyntaxSpan>,
): Int {
    val c = code[i]
    val prevWs = i == 0 || code[i - 1].isWhitespace()
    return when {
        c == '#' && (prevWs || code[i - 1] == ';') -> emitLineComment(code, i, out)
        c == '\'' ->
            (
                code.indexOf('\'', i + 1).let {
                    if (it <
                        0
                    ) {
                        code.length
                    } else {
                        it + 1
                    }
                }
            ).also { out.add(SyntaxSpan(i, it, SyntaxTokenKind.STRING)) }
        c == '"' -> scanQuoted(code, i, '"', true).also { out.add(SyntaxSpan(i, it, SyntaxTokenKind.STRING)) }
        c == '$' -> emitBashVar(code, i, out)
        c == '-' && prevWs && (code.getOrNull(i + 1) == '-' || code.getOrNull(i + 1)?.isLetter() == true) -> emitBashFlag(code, i, out)
        c.isDigit() && (i == 0 || !code[i - 1].isLetterOrDigit()) ->
            scanNumber(
                code,
                i,
            ).also { out.add(SyntaxSpan(i, it, SyntaxTokenKind.NUMBER)) }
        c.isLetter() || c == '_' -> emitBashWord(code, i, keywords, out)
        else -> i + 1
    }
}

private fun emitBashVar(
    code: String,
    i: Int,
    out: MutableList<SyntaxSpan>,
): Int {
    val next = code.getOrNull(i + 1) ?: return i + 1
    val end =
        when {
            next == '{' -> code.indexOf('}', i + 2).let { if (it < 0) code.length else it + 1 }
            next == '?' || next == '@' -> i + 2
            next.isLetterOrDigit() || next == '_' -> scanWord(code, i + 1)
            else -> return i + 1
        }
    out.add(SyntaxSpan(i, end, SyntaxTokenKind.TYPE))
    return end
}

private fun emitBashFlag(
    code: String,
    i: Int,
    out: MutableList<SyntaxSpan>,
): Int {
    var j = i + 1
    while (j < code.length && (code[j].isLetterOrDigit() || code[j] == '-' || code[j] == '_')) j++
    out.add(SyntaxSpan(i, j, SyntaxTokenKind.ANNOTATION))
    return j
}

private fun emitBashWord(
    code: String,
    i: Int,
    keywords: Set<String>,
    out: MutableList<SyntaxSpan>,
): Int {
    val end = scanWord(code, i)
    if (code.getOrNull(end) == '=') {
        out.add(SyntaxSpan(i, end, SyntaxTokenKind.TYPE))
    } else if (code.substring(i, end) in keywords) {
        out.add(SyntaxSpan(i, end, SyntaxTokenKind.KEYWORD))
    }
    return end
}

internal class GeneralTokenizer(
    private val code: String,
    private val lang: String,
) {
    private val out = mutableListOf<SyntaxSpan>()
    private val keywords =
        CodeSyntaxTables.KEYWORDS_BY_LANG[lang]
            ?: if (lang == "JSX") {
                CodeSyntaxTables.KEYWORDS_BY_LANG["JavaScript"]
            } else if (lang == "TSX") {
                CodeSyntaxTables.KEYWORDS_BY_LANG["TypeScript"]
            } else {
                CodeSyntaxTables.GENERIC_KEYWORDS
            }
    private val effectiveKeywords = keywords ?: CodeSyntaxTables.GENERIC_KEYWORDS
    private val useHash = lang in CodeSyntaxTables.HASH_COMMENT_LANGS
    private val useSlash = lang !in setOf("Python", "Ruby")
    private val useTriple = lang == "Python" || lang == "Kotlin" || lang == "Dart"

    fun tokenize(): List<SyntaxSpan> {
        var i = 0
        while (i < code.length) i = step(i)
        return out
    }

    private fun step(i: Int): Int {
        val c = code[i]
        return when {
            useSlash && c == '/' && code.getOrNull(i + 1) == '/' -> emitLineComment(code, i, out)
            useSlash && c == '/' && code.getOrNull(i + 1) == '*' -> emitBlockComment(code, i, out)
            lang == "Lua" && c == '-' && code.getOrNull(i + 1) == '-' -> emitLineComment(code, i, out)
            useHash && c == '#' -> emitLineComment(code, i, out)
            isCPreproc(i) -> emitCPreproc(i)
            isTripleQuote(i) -> emitTripleQuote(i)
            c == '"' || c == '\'' || c == '`' ->
                scanQuoted(
                    code,
                    i,
                    c,
                    c == '`',
                ).also { out.add(SyntaxSpan(i, it, SyntaxTokenKind.STRING)) }
            c == '@' && (code.getOrNull(i + 1)?.isLetter() == true || code.getOrNull(i + 1) == '_') ->
                scanWord(code, i + 1).also {
                    out.add(SyntaxSpan(i, it, SyntaxTokenKind.ANNOTATION))
                }
            c.isDigit() -> scanNumber(code, i).also { out.add(SyntaxSpan(i, it, SyntaxTokenKind.NUMBER)) }
            c.isLetter() || c == '_' -> emitWord(i)
            else -> i + 1
        }
    }

    private fun isCPreproc(i: Int): Boolean = lang in C_PREPROC_LANGS && code[i] == '#' && isLineIndentOnly(code, i)

    private fun emitCPreproc(i: Int): Int {
        var j = i + 1
        while (j < code.length && (code[j].isLetter() || code[j] == '_')) j++
        out.add(SyntaxSpan(i, j, SyntaxTokenKind.ANNOTATION))
        return j
    }

    private fun isTripleQuote(i: Int): Boolean =
        useTriple && (code.startsWith("\"\"\"", i) || (lang == "Python" && code.startsWith("'''", i)))

    private fun emitTripleQuote(i: Int): Int {
        val delim = code.substring(i, i + 3)
        val end = code.indexOf(delim, i + 3).let { if (it < 0) code.length else it + 3 }
        out.add(SyntaxSpan(i, end, SyntaxTokenKind.STRING))
        return end
    }

    private fun emitWord(i: Int): Int {
        val end = scanWord(code, i)
        val word = code.substring(i, end)
        val kind = classifyWord(word, end)
        if (kind != SyntaxTokenKind.PLAIN) {
            val spanEnd = if (lang == "Rust" && kind == SyntaxTokenKind.FUNCTION && code.getOrNull(end) == '!') end + 1 else end
            out.add(SyntaxSpan(i, spanEnd, kind))
            return spanEnd
        }
        return end
    }

    private fun classifyWord(
        word: String,
        end: Int,
    ): SyntaxTokenKind =
        when {
            word in effectiveKeywords -> SyntaxTokenKind.KEYWORD
            lang == "Rust" && code.getOrNull(end) == '!' -> SyntaxTokenKind.FUNCTION
            lookaheadParen(code, end) -> SyntaxTokenKind.FUNCTION
            word in CodeSyntaxTables.COMMON_TYPES -> SyntaxTokenKind.TYPE
            word.length >= 2 && word[0].isUpperCase() && word.any { it.isLowerCase() } -> SyntaxTokenKind.TYPE
            word.length >= 3 && word.all { it.isUpperCase() || it.isDigit() || it == '_' } -> SyntaxTokenKind.ANNOTATION
            else -> SyntaxTokenKind.PLAIN
        }
}

private val JSON_LITERALS = setOf("true", "false", "null")
private val YAML_LITERALS = setOf("true", "false", "null", "yes", "no", "none")
private val C_PREPROC_LANGS = setOf("C", "C++", "C#")

private fun emitLineComment(
    code: String,
    i: Int,
    out: MutableList<SyntaxSpan>,
): Int {
    val end = code.indexOf('\n', i + 1).let { if (it < 0) code.length else it }
    out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
    return end
}

private fun emitBlockComment(
    code: String,
    i: Int,
    out: MutableList<SyntaxSpan>,
): Int {
    val end = code.indexOf("*/", i + 2).let { if (it < 0) code.length else it + 2 }
    out.add(SyntaxSpan(i, end, SyntaxTokenKind.COMMENT))
    return end
}

private fun emitUntil(
    code: String,
    i: Int,
    stop: String,
    skip: Int,
    kind: SyntaxTokenKind,
    out: MutableList<SyntaxSpan>,
): Int {
    val end = code.indexOf(stop, i + skip).let { if (it < 0) code.length else it + stop.length }
    out.add(SyntaxSpan(i, end, kind))
    return end
}

private fun isLineIndentOnly(
    code: String,
    pos: Int,
): Boolean {
    var k = pos - 1
    while (k >= 0 && code[k] != '\n') {
        if (code[k] != ' ' && code[k] != '\t') return false
        k--
    }
    return true
}

private fun scanQuoted(
    code: String,
    start: Int,
    quote: Char,
    multiline: Boolean,
): Int {
    var i = start + 1
    while (i < code.length) {
        val c = code[i]
        if (c == '\\') {
            i += 2
            continue
        }
        if (c == quote) return i + 1
        if (!multiline && c == '\n') return i
        i++
    }
    return code.length
}

private fun scanNumber(
    code: String,
    start: Int,
): Int {
    var i = start
    val radixPrefix = code.getOrNull(i + 1)
    if (code[i] == '0' && radixPrefix != null && radixPrefix in "xXbBoO") {
        i += 2
        while (i < code.length && (code[i].isLetterOrDigit() || code[i] == '_')) i++
        return i
    }
    return scanDecimalOrFloat(code, i)
}

private fun scanDecimalOrFloat(
    code: String,
    start: Int,
): Int {
    var i = start
    var seenDot = false
    var seenExp = false
    while (i < code.length) {
        val c = code[i]
        when {
            c.isDigit() || c == '_' -> i++
            c == '.' && !seenDot && !seenExp && code.getOrNull(i + 1)?.isDigit() == true -> {
                seenDot = true
                i++
            }
            (c == 'e' || c == 'E') && !seenExp -> {
                seenExp = true
                i++
                val sign = code.getOrNull(i)
                if (sign != null && sign in "+-") i++
            }
            c in "fFlLuUdD" -> return i + 1
            else -> return i
        }
    }
    return i
}

private fun scanWord(
    code: String,
    start: Int,
): Int {
    var i = start
    while (i < code.length && (code[i].isLetterOrDigit() || code[i] == '_')) i++
    return i
}

private fun lookaheadParen(
    code: String,
    pos: Int,
): Boolean {
    var i = pos
    while (i < code.length && (code[i] == ' ' || code[i] == '\t')) i++
    return code.getOrNull(i) == '('
}

internal fun sanitizeSpans(
    spans: List<SyntaxSpan>,
    length: Int,
): List<SyntaxSpan> {
    if (spans.isEmpty()) return emptyList()
    val sorted = spans.sortedWith(compareBy({ it.start }, { it.end }))
    val out = ArrayList<SyntaxSpan>(sorted.size)
    var cursor = 0
    for (span in sorted) {
        val s = span.start.coerceIn(0, length)
        val e = span.end.coerceIn(0, length)
        if (e <= s || s < cursor) continue
        out.add(SyntaxSpan(s, e, span.kind))
        cursor = e
    }
    return out
}
