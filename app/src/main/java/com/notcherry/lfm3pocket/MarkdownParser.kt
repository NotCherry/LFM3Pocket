package com.notcherry.lfm3pocket

/**
 * In-house markdown subset parser (U07). No Markwon.
 * Supports: bold/italic, headings, unordered/ordered lists, fenced code, links.
 * On failure: single plain-text paragraph (never throws to callers of [parse]).
 */
sealed class MdInline {
    data class Text(val value: String) : MdInline()
    data class Bold(val children: List<MdInline>) : MdInline()
    data class Italic(val children: List<MdInline>) : MdInline()
    data class Code(val value: String) : MdInline()
    data class Link(val text: String, val url: String) : MdInline()
}

sealed class MdBlock {
    data class Paragraph(val inlines: List<MdInline>) : MdBlock()
    data class Heading(val level: Int, val inlines: List<MdInline>) : MdBlock()
    data class BulletList(val items: List<List<MdInline>>) : MdBlock()
    data class OrderedList(val items: List<List<MdInline>>, val startNumber: Int = 1) : MdBlock()
    data class CodeFence(val language: String, val code: String) : MdBlock()
}

object MarkdownParser {
    fun parse(source: String): List<MdBlock> {
        return try {
            parseBlocks(source.replace("\r\n", "\n").replace('\r', '\n'))
        } catch (_: Exception) {
            listOf(MdBlock.Paragraph(listOf(MdInline.Text(source))))
        }
    }

    /** Flatten inlines to plain text (JVM assertions / fallbacks). */
    fun plainText(blocks: List<MdBlock>): String {
        return blocks.joinToString("\n") { block ->
            when (block) {
                is MdBlock.Paragraph -> inlinesPlain(block.inlines)
                is MdBlock.Heading -> inlinesPlain(block.inlines)
                is MdBlock.BulletList -> block.items.joinToString("\n") { "• " + inlinesPlain(it) }
                is MdBlock.OrderedList -> block.items.mapIndexed { i, item ->
                    "${block.startNumber + i}. ${inlinesPlain(item)}"
                }.joinToString("\n")
                is MdBlock.CodeFence -> block.code
            }
        }
    }

    fun inlinesPlain(inlines: List<MdInline>): String = buildString {
        for (inline in inlines) {
            when (inline) {
                is MdInline.Text -> append(inline.value)
                is MdInline.Bold -> append(inlinesPlain(inline.children))
                is MdInline.Italic -> append(inlinesPlain(inline.children))
                is MdInline.Code -> append(inline.value)
                is MdInline.Link -> append(inline.text)
            }
        }
    }

    private fun parseBlocks(source: String): List<MdBlock> =
        if (source.isEmpty()) emptyList() else scanBlocks(source.split('\n'))

    internal fun parseInlines(text: String): List<MdInline> =
        if (text.isEmpty()) emptyList() else InlineScanner(text).scan()
}

private data class FenceOpen(val indent: Int, val tickCount: Int, val language: String) {
    fun isClose(line: String): Boolean {
        val closeIndent = countCharRun(line, 0, ' ')
        val ticks = if (closeIndent <= 3) countCharRun(line, closeIndent, '`') else 0
        return ticks >= tickCount && line.substring(closeIndent + ticks).all { it == ' ' || it == '\t' }
    }

    fun stripIndent(line: String): String {
        var strip = 0
        while (strip < indent && strip < line.length && line[strip] == ' ') strip++
        return if (strip == 0) line else line.substring(strip)
    }
}

private val BULLET = Regex("""^\s*[-*+]\s+""")
private val ORDERED = Regex("""^\s*\d+\.\s+""")
private val ORDERED_START = Regex("""^\s*(\d+)\.\s+""")
private val TABLE_SEPARATOR = Regex("""^:?-{2,}:?(?:\s*\|\s*:?-{2,}:?)+$""")

private fun scanBlocks(lines: List<String>): List<MdBlock> {
    val blocks = mutableListOf<MdBlock>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val fence = fenceOpen(line)
        when {
            fence != null -> {
                val (block, nextIndex) = readCodeFence(lines, i, fence)
                blocks.add(block)
                i = nextIndex
            }
            i == lines.lastIndex && isPartialFenceLine(line) -> {
                // Incomplete streaming fence opener (e.g. "`", "``", "``py"): keep as literal text.
                blocks.add(MdBlock.Paragraph(listOf(MdInline.Text(line))))
                i++
            }
            headingLevel(line) > 0 -> {
                val level = headingLevel(line)
                val content = line.dropWhile { it == '#' }.trimStart()
                blocks.add(MdBlock.Heading(level, MarkdownParser.parseInlines(content)))
                i++
            }
            BULLET.containsMatchIn(line) -> {
                val (items, nextIndex) = readListItems(lines, i, BULLET)
                blocks.add(MdBlock.BulletList(items))
                i = nextIndex
            }
            ORDERED.containsMatchIn(line) -> {
                val startNum = ORDERED_START.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                val (items, nextIndex) = readListItems(lines, i, ORDERED)
                blocks.add(MdBlock.OrderedList(items, startNum))
                i = nextIndex
            }
            line.isBlank() -> i++
            else -> {
                val (block, nextIndex) = readParagraph(lines, i)
                blocks.add(block)
                i = nextIndex
            }
        }
    }
    return blocks
}

private fun readCodeFence(
    lines: List<String>,
    startIndex: Int,
    fence: FenceOpen,
): Pair<MdBlock.CodeFence, Int> {
    val code = StringBuilder()
    var i = startIndex + 1
    while (i < lines.size && !fence.isClose(lines[i])) {
        if (code.isNotEmpty()) code.append('\n')
        code.append(fence.stripIndent(lines[i]))
        i++
    }
    val next = if (i < lines.size) i + 1 else i
    return MdBlock.CodeFence(fence.language, code.toString()) to next
}

private fun readListItems(
    lines: List<String>,
    startIndex: Int,
    marker: Regex,
): Pair<List<List<MdInline>>, Int> {
    val items = mutableListOf<List<MdInline>>()
    var i = startIndex
    while (i < lines.size && marker.containsMatchIn(lines[i])) {
        items.add(MarkdownParser.parseInlines(lines[i].replaceFirst(marker, "").trimStart()))
        i++
    }
    return items to i
}

private fun readParagraph(lines: List<String>, startIndex: Int): Pair<MdBlock.Paragraph, Int> {
    val firstLine = lines[startIndex]
    val para = StringBuilder(firstLine)
    var prevLine = firstLine
    var i = startIndex + 1
    while (i < lines.size && isParagraphContinuation(lines, i)) {
        val nextLine = lines[i]
        val preserveNewline = isTableLine(prevLine) || isTableLine(nextLine) || prevLine.endsWith("  ")
        if (preserveNewline) {
            para.append('\n').append(nextLine.trimEnd())
        } else {
            para.append(' ').append(nextLine.trim())
        }
        prevLine = nextLine
        i++
    }
    return MdBlock.Paragraph(MarkdownParser.parseInlines(para.toString())) to i
}

private fun isParagraphContinuation(lines: List<String>, index: Int): Boolean {
    val line = lines[index]
    val isPartialLast = index == lines.lastIndex && isPartialFenceLine(line)
    return line.isNotBlank() &&
        fenceOpen(line) == null &&
        !isPartialLast &&
        headingLevel(line) == 0 &&
        !BULLET.containsMatchIn(line) &&
        !ORDERED.containsMatchIn(line)
}

private fun countCharRun(line: String, start: Int, ch: Char): Int {
    var n = 0
    while (start + n < line.length && line[start + n] == ch) n++
    return n
}

private fun fenceOpen(line: String): FenceOpen? {
    val indent = countCharRun(line, 0, ' ')
    val ticks = if (indent <= 3) countCharRun(line, indent, '`') else 0
    return if (ticks >= 3) FenceOpen(indent, ticks, line.substring(indent + ticks).trim()) else null
}

private fun isPartialFenceLine(line: String): Boolean {
    val indent = countCharRun(line, 0, ' ')
    val ticks = if (indent <= 3) countCharRun(line, indent, '`') else 0
    return ticks in 1..2 && line.substring(indent + ticks).all { it.isLetterOrDigit() || it in "_+#.-" }
}

private fun isTableLine(line: String): Boolean {
    val trimmed = line.trim()
    val isPipe = trimmed.startsWith('|') || trimmed.endsWith('|') || trimmed.count { it == '|' } >= 2
    val isBoxRule = trimmed.startsWith('+') && trimmed.endsWith('+') && trimmed.contains('-')
    return trimmed.isNotEmpty() && (isPipe || isBoxRule || TABLE_SEPARATOR.matches(trimmed))
}

private fun headingLevel(line: String): Int {
    val n = countCharRun(line, 0, '#')
    return if (n in 1..6 && n < line.length && line[n] == ' ') n else 0
}

private class InlineScanner(private val text: String) {
    private val out = mutableListOf<MdInline>()
    private val plain = StringBuilder()
    private var i = 0
    // Negative-lookup caches prevent O(N^2) rescanning on unclosed streaming markers.
    private var noBoldStar = false
    private var noBoldUnder = false
    private var noStar = false
    private var noUnder = false
    private var noTick = false
    private var noCloseBracket = false
    private var noCloseParen = false

    fun scan(): List<MdInline> {
        while (i < text.length) {
            val matched = when (text[i]) {
                '*' -> tryEmphasis("*", "**", isBold = text.startsWith("**", i))
                '_' -> tryEmphasis("_", "__", isBold = text.startsWith("__", i))
                '`' -> tryCode()
                '[' -> tryLink()
                else -> false
            }
            if (!matched) {
                plain.append(text[i])
                i++
            }
        }
        flush()
        return out
    }

    private fun flush() {
        if (plain.isNotEmpty()) {
            out.add(MdInline.Text(plain.toString()))
            plain.clear()
        }
    }

    private fun tryEmphasis(single: String, double: String, isBold: Boolean): Boolean =
        tryDelimited(if (isBold) double else single, bold = isBold)

    private fun tryDelimited(marker: String, bold: Boolean): Boolean {
        val contentStart = i + marker.length
        val end = if (isMarkerMissing(marker)) -1 else text.indexOf(marker, contentStart)
        if (end == -1) markMissing(marker)
        val matched = end > contentStart
        if (matched) {
            flush()
            val inner = MarkdownParser.parseInlines(text.substring(contentStart, end))
            out.add(if (bold) MdInline.Bold(inner) else MdInline.Italic(inner))
            i = end + marker.length
        }
        return matched
    }

    private fun isMarkerMissing(marker: String): Boolean = when (marker) {
        "**" -> noBoldStar
        "__" -> noBoldUnder
        "*" -> noStar
        "_" -> noUnder
        else -> false
    }

    private fun markMissing(marker: String) {
        when (marker) {
            "**" -> noBoldStar = true
            "__" -> noBoldUnder = true
            "*" -> noStar = true
            "_" -> noUnder = true
        }
    }

    private fun tryCode(): Boolean {
        val end = if (noTick) -1 else text.indexOf('`', i + 1)
        if (end == -1) noTick = true
        val matched = end > i
        if (end == i + 1) {
            // Never emit empty MdInline.Code("") for bare `` while streaming.
            plain.append("``")
            i = end + 1
        } else if (end > i + 1) {
            flush()
            out.add(MdInline.Code(text.substring(i + 1, end)))
            i = end + 1
        }
        return matched
    }

    private fun tryLink(): Boolean {
        val closeBracket = findCloseBracket()
        val closeParen = findCloseParen(closeBracket)
        val matched = closeBracket > i && closeParen > closeBracket
        if (matched) {
            flush()
            out.add(MdInline.Link(text.substring(i + 1, closeBracket), text.substring(closeBracket + 2, closeParen)))
            i = closeParen + 1
        }
        return matched
    }

    private fun findCloseBracket(): Int {
        val idx = if (noCloseBracket || noCloseParen) -1 else text.indexOf(']', i + 1)
        if (idx == -1 && !noCloseParen) noCloseBracket = true
        return idx
    }

    private fun findCloseParen(closeBracket: Int): Int {
        val hasOpenParen = closeBracket > i && closeBracket + 1 < text.length && text[closeBracket + 1] == '('
        val idx = if (hasOpenParen) text.indexOf(')', closeBracket + 2) else -1
        if (hasOpenParen && idx == -1) noCloseParen = true
        return idx
    }
}
