@file:Suppress(
    "CyclomaticComplexMethod",
    "ComplexCondition",
    "LoopWithTooManyJumpStatements",
    "MaxLineLength",
    "ReturnCount",
    "TooManyFunctions",
) // Hand-written O(N) inline markdown scanner with negative-lookup caches.

package com.notcherry.lfm3pocket

import java.util.Locale

/**
 * Precedence-correct, O(N)-safe inline markdown scanner used by [MarkdownParser].
 * Negative-lookup caches prevent O(N^2) rescanning on unclosed streaming markers.
 */
internal class MarkdownInlineParser(
    private val text: String,
    private val streaming: Boolean,
    private val depth: Int,
) {
    private val out = mutableListOf<MdInline>()
    private val plain = StringBuilder()
    private var i = 0
    private var noBoldStar = false
    private var noBoldUnder = false
    private var noTripleStar = false
    private var noStar = false
    private var noUnder = false
    private var noTick = false
    private var noTilde = false
    private var noEq = false
    private var noDollar = false
    private var noCloseBracket = false
    private var noCloseParen = false

    fun scan(): List<MdInline> {
        if (text.isEmpty()) return emptyList()
        if (depth > MAX_INLINE_DEPTH) return listOf(MdInline.Text(text))
        while (i < text.length) {
            if (!tryStep()) {
                plain.append(text[i])
                i++
            }
        }
        flush()
        return out
    }

    private fun tryStep(): Boolean {
        val c = text[i]
        return when (c) {
            '\n' -> emitBreak()
            '\\' -> tryBackslashOrParenMath()
            '`' -> tryCodeSpan()
            '$' -> tryInlineMath()
            '&' -> tryEntity()
            '<' -> tryInlineHtml() || tryAngleAutolink()
            '!' -> tryImage()
            '[' -> tryFootnoteRef() || tryLinkOrImage(i, isImage = false)
            'h' -> tryBareUrl()
            '*' -> tryStarEmphasis()
            '_' -> tryUnderscoreEmphasis()
            '~' -> tryDelimited("~~", streamingAllowed = true, ::markNoTilde, { noTilde }) { MdInline.Strikethrough(it) }
            '=' -> tryDelimited("==", streamingAllowed = false, ::markNoEq, { noEq }) { MdInline.Highlight(it) }
            else -> false
        }
    }

    private fun flush() {
        if (plain.isNotEmpty()) {
            out.add(MdInline.Text(plain.toString()))
            plain.clear()
        }
    }

    private fun emitBreak(): Boolean {
        flush()
        out.add(MdInline.LineBreak)
        i++
        return true
    }

    private fun tryBackslashOrParenMath(): Boolean {
        if (i + 1 >= text.length) return false
        val next = text[i + 1]
        if (next == '(') {
            val close = text.indexOf("\\)", i + 2)
            if (close > i + 2) {
                flush()
                out.add(MdInline.Math(text.substring(i + 2, close).trim()))
                i = close + 2
                return true
            }
            if (streaming) {
                flush()
                out.add(MdInline.Math(text.substring(i + 2).trim()))
                i = text.length
                return true
            }
        }
        if (next in ESCAPABLE_CHARS) {
            plain.append(next)
            i += 2
            return true
        }
        return false
    }

    private fun tryCodeSpan(): Boolean {
        var run = 0
        while (i + run < text.length && text[i + run] == '`') run++
        val close = if (noTick && run == 1) -1 else findMatchingBackticks(text, i + run, run)
        if (close >= 0) {
            val raw = text.substring(i + run, close)
            if (raw.isEmpty()) {
                // Never emit empty MdInline.Code("") for bare `` while streaming.
                plain.append(text, i, close + run)
            } else {
                flush()
                out.add(MdInline.Code(trimSingleSpace(raw)))
            }
            i = close + run
            return true
        }
        if (run == 1) noTick = true
        if (streaming && i + run < text.length) {
            flush()
            out.add(MdInline.Code(text.substring(i + run)))
            i = text.length
            return true
        }
        plain.append(text, i, i + run)
        i += run
        return true
    }

    private fun tryInlineMath(): Boolean {
        if (noDollar || !canOpenDollarMath()) return false
        val close = findInlineMathClose(text, i + 1)
        if (close > i + 1) {
            flush()
            out.add(MdInline.Math(text.substring(i + 1, close).trim()))
            i = close + 1
            return true
        }
        if (text.indexOf('$', i + 1) == -1) noDollar = true
        return false
    }

    private fun canOpenDollarMath(): Boolean {
        val prevOk = i == 0 || text[i - 1] != '\\'
        val nextOk = i + 1 < text.length && !text[i + 1].isWhitespace() && text[i + 1] != '$'
        return prevOk && nextOk
    }

    private fun tryEntity(): Boolean {
        val semi = text.indexOf(';', i + 1)
        if (semi <= i + 1 || semi - i > 12) return false
        val decoded = decodeEntity(text.substring(i + 1, semi)) ?: return false
        plain.append(decoded)
        i = semi + 1
        return true
    }

    private fun tryInlineHtml(): Boolean {
        val br = BR_TAG.matchAt(text, i)
        if (br != null) {
            flush()
            out.add(MdInline.LineBreak)
            i = br.range.last + 1
            return true
        }
        val pair = INLINE_HTML_TAG.matchAt(text, i) ?: return false
        val node = buildHtmlInline(pair.groupValues[1].lowercase(Locale.ROOT), pair.groupValues[2]) ?: return false
        flush()
        out.add(node)
        i = pair.range.last + 1
        return true
    }

    private fun buildHtmlInline(
        tag: String,
        inner: String,
    ): MdInline? =
        when (tag) {
            "kbd" -> MdInline.Kbd(inner.trim())
            "sup" -> MdInline.Superscript(inner)
            "sub" -> MdInline.Subscript(inner)
            "u" -> MdInline.Underline(childInlines(inner))
            "mark" -> MdInline.Highlight(childInlines(inner))
            "del", "s", "strike" -> MdInline.Strikethrough(childInlines(inner))
            "b", "strong" -> MdInline.Bold(childInlines(inner))
            "i", "em" -> MdInline.Italic(childInlines(inner))
            "code" -> if (inner.isEmpty()) null else MdInline.Code(inner)
            else -> null
        }

    private fun tryAngleAutolink(): Boolean {
        val close = text.indexOf('>', i + 1)
        if (close <= i + 1) return false
        val inner = text.substring(i + 1, close)
        if (inner.contains(' ') || inner.contains('\n')) return false
        if (MarkdownParser.sanitizeUrl(inner) == null) return false
        flush()
        out.add(MdInline.Link(inner, inner, listOf(MdInline.Text(inner))))
        i = close + 1
        return true
    }

    private fun tryImage(): Boolean = i + 1 < text.length && text[i + 1] == '[' && tryLinkOrImage(i + 1, isImage = true)

    private fun tryFootnoteRef(): Boolean {
        if (i + 1 >= text.length || text[i + 1] != '^') return false
        val close = text.indexOf(']', i + 2)
        if (close <= i + 2 || close - i > 24) return false
        val id = text.substring(i + 2, close)
        if (!id.all { it.isLetterOrDigit() || it == '-' || it == '_' }) return false
        flush()
        out.add(MdInline.FootnoteRef(id))
        i = close + 1
        return true
    }

    private fun tryLinkOrImage(
        bracketStart: Int,
        isImage: Boolean,
    ): Boolean {
        if (noCloseBracket || noCloseParen) return false
        val closeBracket = findMatchingBracket(text, bracketStart)
        if (closeBracket < 0) {
            noCloseBracket = true
            return false
        }
        if (closeBracket + 1 >= text.length || text[closeBracket + 1] != '(') return false
        val label = text.substring(bracketStart + 1, closeBracket)
        val urlEnd = findBalancedParen(text, closeBracket + 2)
        if (urlEnd < 0) return handleUnclosedLink(label, isImage)
        val rawUrl = cleanLinkDestination(text.substring(closeBracket + 2, urlEnd))
        flush()
        out.add(makeLinkOrImageNode(label, rawUrl, isImage))
        i = urlEnd + 1
        return true
    }

    private fun handleUnclosedLink(
        label: String,
        isImage: Boolean,
    ): Boolean {
        noCloseParen = true
        if (!streaming || isImage) return false
        flush()
        out.add(MdInline.Text(MarkdownParser.inlinesPlain(childInlines(label))))
        i = text.length
        return true
    }

    private fun makeLinkOrImageNode(
        label: String,
        rawUrl: String,
        isImage: Boolean,
    ): MdInline {
        if (isImage) return MdInline.Image(alt = label, url = rawUrl)
        val labelInlines = childInlines(label)
        return MdInline.Link(MarkdownParser.inlinesPlain(labelInlines), rawUrl, labelInlines)
    }

    private fun tryBareUrl(): Boolean {
        val isHttp = text.startsWith("https://", i) || text.startsWith("http://", i)
        if (!isHttp || (i > 0 && text[i - 1].isLetterOrDigit())) return false
        var end = i
        while (end < text.length && !text[end].isWhitespace() && text[end] != '<' && text[end] != '>') end++
        val url = trimTrailingUrlPunct(text.substring(i, end))
        if (url.length <= 10 || MarkdownParser.sanitizeUrl(url) == null) return false
        flush()
        out.add(MdInline.Link(url, url, listOf(MdInline.Text(url))))
        i += url.length
        return true
    }

    private fun tryStarEmphasis(): Boolean {
        if (text.startsWith("***", i)) {
            return tryDelimited("***", streamingAllowed = true, { noTripleStar = true }, { noTripleStar }) {
                MdInline.BoldItalic(it)
            }
        }
        if (text.startsWith("**", i)) {
            return tryDelimited("**", streamingAllowed = true, { noBoldStar = true }, { noBoldStar }) {
                MdInline.Bold(it)
            }
        }
        if (noStar || !canOpenSingleEmphasis('*')) return false
        val end = findSingleEmphasisClose(text, i + 1, '*', wordBoundary = false)
        if (end <= i + 1) {
            noStar = true
            return false
        }
        flush()
        out.add(MdInline.Italic(childInlines(text.substring(i + 1, end))))
        i = end + 1
        return true
    }

    private fun tryUnderscoreEmphasis(): Boolean {
        if (text.startsWith("__", i) && isLeftWordBoundary(text, i)) {
            if (noBoldUnder) return false
            val end = findClosingDelimiter(text, i + 2, "__", wordBoundary = true)
            if (end <= i + 2) {
                noBoldUnder = true
                return false
            }
            flush()
            out.add(MdInline.Bold(childInlines(text.substring(i + 2, end))))
            i = end + 2
            return true
        }
        if (noUnder || !isLeftWordBoundary(text, i) || !canOpenSingleEmphasis('_')) return false
        val end = findSingleEmphasisClose(text, i + 1, '_', wordBoundary = true)
        if (end <= i + 1) {
            noUnder = true
            return false
        }
        flush()
        out.add(MdInline.Italic(childInlines(text.substring(i + 1, end))))
        i = end + 1
        return true
    }

    private fun canOpenSingleEmphasis(ch: Char): Boolean = i + 1 < text.length && !text[i + 1].isWhitespace() && text[i + 1] != ch

    private fun tryDelimited(
        delim: String,
        streamingAllowed: Boolean,
        markMissing: () -> Unit,
        isMissing: () -> Boolean,
        wrap: (List<MdInline>) -> MdInline,
    ): Boolean {
        if (isMissing()) return false
        val start = i + delim.length
        val end = findClosingDelimiter(text, start, delim, wordBoundary = false)
        if (end > start) {
            flush()
            out.add(wrap(childInlines(text.substring(start, end))))
            i = end + delim.length
            return true
        }
        markMissing()
        if (streaming && streamingAllowed && start < text.length && !text[start].isWhitespace()) {
            flush()
            out.add(wrap(childInlines(text.substring(start))))
            i = text.length
            return true
        }
        return false
    }

    private fun markNoTilde() {
        noTilde = true
    }

    private fun markNoEq() {
        noEq = true
    }

    private fun childInlines(sub: String): List<MdInline> = MarkdownInlineParser(sub, streaming, depth + 1).scan()

    companion object {
        private const val MAX_INLINE_DEPTH = 8
        private const val ESCAPABLE_CHARS = "\\`*_{}[]()#+-.!~|$<>"
        private val BR_TAG = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
        private val INLINE_HTML_TAG =
            Regex(
                """<(kbd|sup|sub|u|mark|del|s|strike|b|strong|i|em|code)>(.*?)</\1>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            )
    }
}

internal fun trimSingleSpace(raw: String): String =
    if (raw.length >= 2 && raw.startsWith(' ') && raw.endsWith(' ') && raw.any { it != ' ' }) {
        raw.substring(1, raw.length - 1)
    } else {
        raw
    }

internal fun findMatchingBackticks(
    text: String,
    start: Int,
    runLen: Int,
): Int {
    var i = start
    while (i < text.length) {
        if (text[i] == '`') {
            var r = 0
            while (i + r < text.length && text[i + r] == '`') r++
            if (r == runLen) return i
            i += r
        } else {
            i++
        }
    }
    return -1
}

private fun skipCodeSpanOrEscape(
    text: String,
    pos: Int,
): Int {
    if (text[pos] == '\\') return pos + 2
    var r = 0
    while (pos + r < text.length && text[pos + r] == '`') r++
    val close = findMatchingBackticks(text, pos + r, r)
    return if (close >= 0) close + r else pos + r
}

private fun findClosingDelimiter(
    text: String,
    start: Int,
    delim: String,
    wordBoundary: Boolean,
): Int {
    var i = start
    while (i <= text.length - delim.length) {
        val c = text[i]
        if (c == '\\' || c == '`') {
            i = skipCodeSpanOrEscape(text, i)
            continue
        }
        val match = text.startsWith(delim, i) && i > start && !text[i - 1].isWhitespace()
        if (match && (!wordBoundary || isRightWordBoundary(text, i + delim.length))) return i
        i++
    }
    return -1
}

private fun findSingleEmphasisClose(
    text: String,
    start: Int,
    ch: Char,
    wordBoundary: Boolean,
): Int {
    var i = start
    while (i < text.length) {
        val cur = text[i]
        if (cur == '\\' || cur == '`') {
            i = skipCodeSpanOrEscape(text, i)
            continue
        }
        if (cur == ch) {
            if (i + 1 < text.length && text[i + 1] == ch) {
                i += 2
                continue
            }
            if (i > start && !text[i - 1].isWhitespace() && (!wordBoundary || isRightWordBoundary(text, i + 1))) {
                return i
            }
        }
        i++
    }
    return -1
}

private fun findInlineMathClose(
    text: String,
    start: Int,
): Int {
    var i = start
    while (i < text.length) {
        val c = text[i]
        if (c == '\\') {
            i += 2
            continue
        }
        if (c == '\n') return -1
        if (c == '$' && i > start) {
            // Whitespace before '$' indicates a new opening '$' (e.g. "Pay $5 where $x = 1$").
            if (text[i - 1].isWhitespace()) return -1
            if (i + 1 >= text.length || !text[i + 1].isDigit()) return i
        }
        i++
    }
    return -1
}

private fun findMatchingBracket(
    text: String,
    bracketStart: Int,
): Int {
    var j = bracketStart + 1
    var depth = 1
    while (j < text.length && depth > 0) {
        when (text[j]) {
            '\\', '`' -> j = skipCodeSpanOrEscape(text, j)
            '[' -> {
                depth++
                j++
            }
            ']' -> {
                depth--
                j++
            }
            else -> j++
        }
    }
    return if (depth == 0) j - 1 else -1
}

private fun findBalancedParen(
    text: String,
    urlStart: Int,
): Int {
    var k = urlStart
    var depth = 0
    while (k < text.length) {
        val ch = text[k]
        when {
            ch == '\\' && k + 1 < text.length -> k += 2
            ch == '(' -> {
                depth++
                k++
            }
            ch == ')' -> {
                if (depth == 0) return k
                depth--
                k++
            }
            else -> k++
        }
    }
    return -1
}

private fun cleanLinkDestination(raw: String): String {
    var url = raw.trim()
    val spaceIdx = url.indexOfFirst { it.isWhitespace() }
    if (spaceIdx > 0 && (url.substring(spaceIdx).trim().startsWith('"') || url.substring(spaceIdx).trim().startsWith('\''))) {
        url = url.substring(0, spaceIdx)
    }
    return if (url.startsWith('<') && url.endsWith('>')) url.substring(1, url.length - 1).trim() else url
}

private fun trimTrailingUrlPunct(raw: String): String {
    var end = raw.length
    while (end > 0) {
        val last = raw[end - 1]
        val trim =
            last in ".,;:!?" ||
                (last == ')' && raw.substring(0, end).count { it == ')' } > raw.substring(0, end).count { it == '(' }) ||
                (last == ']' && raw.substring(0, end).count { it == ']' } > raw.substring(0, end).count { it == '[' })
        if (trim) end-- else break
    }
    return raw.substring(0, end)
}

private fun isLeftWordBoundary(
    text: String,
    pos: Int,
): Boolean = pos == 0 || !text[pos - 1].isLetterOrDigit()

private fun isRightWordBoundary(
    text: String,
    end: Int,
): Boolean = end >= text.length || !text[end].isLetterOrDigit()

private fun decodeEntity(name: String): String? {
    val staticMap =
        mapOf(
            "amp" to "&",
            "lt" to "<",
            "gt" to ">",
            "quot" to "\"",
            "apos" to "'",
            "nbsp" to "\u00A0",
            "mdash" to "—",
            "ndash" to "–",
            "hellip" to "…",
            "times" to "×",
            "minus" to "−",
            "plusmn" to "±",
            "copy" to "©",
            "reg" to "®",
            "deg" to "°",
        )
    staticMap[name]?.let { return it }
    val cp =
        when {
            name.startsWith("#x", ignoreCase = true) -> name.substring(2).toIntOrNull(16)
            name.startsWith('#') -> name.substring(1).toIntOrNull(10)
            else -> null
        } ?: return null
    val valid = cp in 0x20..0xD7FF || cp in 0xE000..0x10FFFF
    return if (valid) String(Character.toChars(cp)) else null
}
