@file:Suppress(
    "CyclomaticComplexMethod",
    "ComplexCondition",
    "LoopWithTooManyJumpStatements",
    "MaxLineLength",
    "ReturnCount",
    "TooManyFunctions",
) // Hand-written O(N) block markdown parser with bounded depth.

package com.notcherry.lfm3pocket

import java.util.Locale

/**
 * In-house mobile-first block Markdown parser (U07 rework). Zero Markwon/WebView dependencies.
 * Preserves origin/main invariants: indented fences (0–3 spaces stripped, 4+ stay text),
 * partial streaming fence openers, ASCII box tables keeping newlines, and O(N) inline caches.
 */
enum class TableAlign { LEFT, CENTER, RIGHT }

enum class CalloutKind { NOTE, TIP, IMPORTANT, WARNING, CAUTION }

data class MdListItem(
    val blocks: List<MdBlock>,
    val checked: Boolean? = null,
)

data class FootnoteDef(
    val id: String,
    val inlines: List<MdInline>,
)

sealed class MdInline {
    data class Text(
        val value: String,
    ) : MdInline()

    object LineBreak : MdInline()

    data class Bold(
        val children: List<MdInline>,
    ) : MdInline()

    data class Italic(
        val children: List<MdInline>,
    ) : MdInline()

    data class BoldItalic(
        val children: List<MdInline>,
    ) : MdInline()

    data class Strikethrough(
        val children: List<MdInline>,
    ) : MdInline()

    data class Underline(
        val children: List<MdInline>,
    ) : MdInline()

    data class Highlight(
        val children: List<MdInline>,
    ) : MdInline()

    data class Superscript(
        val text: String,
    ) : MdInline()

    data class Subscript(
        val text: String,
    ) : MdInline()

    data class Kbd(
        val label: String,
    ) : MdInline()

    data class Code(
        val value: String,
    ) : MdInline()

    data class Math(
        val latex: String,
    ) : MdInline()

    data class Link(
        val text: String,
        val url: String,
        val labelInlines: List<MdInline> = listOf(Text(text)),
    ) : MdInline()

    data class Image(
        val alt: String,
        val url: String,
    ) : MdInline()

    data class FootnoteRef(
        val id: String,
    ) : MdInline()
}

sealed class MdBlock {
    data class Paragraph(
        val inlines: List<MdInline>,
    ) : MdBlock()

    data class Heading(
        val level: Int,
        val inlines: List<MdInline>,
    ) : MdBlock()

    data class BulletList(
        val items: List<MdListItem>,
    ) : MdBlock()

    data class OrderedList(
        val items: List<MdListItem>,
        val startNumber: Int = 1,
    ) : MdBlock()

    data class CodeFence(
        val language: String,
        val code: String,
        val closed: Boolean = true,
    ) : MdBlock()

    data class BlockQuote(
        val blocks: List<MdBlock>,
    ) : MdBlock()

    data class Callout(
        val kind: CalloutKind,
        val title: String?,
        val blocks: List<MdBlock>,
    ) : MdBlock()

    data class Table(
        val headers: List<List<MdInline>>,
        val alignments: List<TableAlign>,
        val rows: List<List<List<MdInline>>>,
    ) : MdBlock()

    data class MathBlock(
        val latex: String,
        val closed: Boolean = true,
    ) : MdBlock()

    object HorizontalRule : MdBlock()

    data class Details(
        val summary: List<MdInline>,
        val blocks: List<MdBlock>,
    ) : MdBlock()

    data class Footnotes(
        val definitions: List<FootnoteDef>,
    ) : MdBlock()
}

object MarkdownParser {
    private val ALLOWED_SCHEMES = arrayOf("http://", "https://", "mailto:", "tel:")

    fun parse(
        source: String,
        streaming: Boolean = false,
    ): List<MdBlock> =
        try {
            val normalized = source.replace("\r\n", "\n").replace('\r', '\n')
            if (normalized.isEmpty()) {
                emptyList()
            } else {
                val footnotes = mutableListOf<FootnoteDef>()
                val blocks = MarkdownBlockScanner(streaming, footnotes).scan(normalized.split('\n'), depth = 0)
                if (footnotes.isEmpty()) blocks else blocks + MdBlock.Footnotes(footnotes)
            }
        } catch (_: Exception) {
            listOf(MdBlock.Paragraph(listOf(MdInline.Text(source))))
        }

    fun parse(source: String): List<MdBlock> = parse(source, streaming = false)

    fun sanitizeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.code <= 0x20 || it.code == 0x7F }) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        return if (ALLOWED_SCHEMES.any { lower.startsWith(it) }) trimmed else null
    }

    fun plainText(blocks: List<MdBlock>): String = blocks.joinToString("\n", transform = ::blockPlain)

    private fun blockPlain(block: MdBlock): String =
        when (block) {
            is MdBlock.Paragraph -> inlinesPlain(block.inlines)
            is MdBlock.Heading -> inlinesPlain(block.inlines)
            is MdBlock.BulletList -> block.items.joinToString("\n") { bulletPrefix(it.checked) + plainText(it.blocks) }
            is MdBlock.OrderedList ->
                block.items
                    .mapIndexed { i, item ->
                        "${block.startNumber + i}. ${plainText(item.blocks)}"
                    }.joinToString("\n")
            is MdBlock.CodeFence -> block.code
            is MdBlock.BlockQuote -> plainText(block.blocks)
            is MdBlock.Callout -> joinTitleAndBody(block.title ?: block.kind.name, plainText(block.blocks))
            is MdBlock.Table -> tablePlain(block)
            is MdBlock.MathBlock -> MathFormatter.toPlainUnicode(block.latex)
            is MdBlock.HorizontalRule -> "---"
            is MdBlock.Details -> joinTitleAndBody(inlinesPlain(block.summary), plainText(block.blocks))
            is MdBlock.Footnotes -> block.definitions.joinToString("\n") { "[${it.id}] ${inlinesPlain(it.inlines)}" }
        }

    fun inlinesPlain(inlines: List<MdInline>): String =
        buildString {
            for (inline in inlines) {
                append(inlinePlain(inline))
            }
        }

    private fun inlinePlain(inline: MdInline): String =
        when (inline) {
            is MdInline.Text -> inline.value
            is MdInline.LineBreak -> "\n"
            is MdInline.Bold -> inlinesPlain(inline.children)
            is MdInline.Italic -> inlinesPlain(inline.children)
            is MdInline.BoldItalic -> inlinesPlain(inline.children)
            is MdInline.Strikethrough -> inlinesPlain(inline.children)
            is MdInline.Underline -> inlinesPlain(inline.children)
            is MdInline.Highlight -> inlinesPlain(inline.children)
            is MdInline.Superscript -> inline.text
            is MdInline.Subscript -> inline.text
            is MdInline.Kbd -> inline.label
            is MdInline.Code -> inline.value
            is MdInline.Math -> MathFormatter.toPlainUnicode(inline.latex)
            is MdInline.Link -> inlinesPlain(inline.labelInlines)
            is MdInline.Image -> inline.alt.ifBlank { inline.url }
            is MdInline.FootnoteRef -> "[${inline.id}]"
        }

    internal fun parseInlines(
        text: String,
        streaming: Boolean = false,
    ): List<MdInline> = MarkdownInlineParser(text, streaming, depth = 0).scan()

    private fun bulletPrefix(checked: Boolean?): String =
        when (checked) {
            true -> "☑ "
            false -> "☐ "
            null -> "• "
        }

    private fun joinTitleAndBody(
        title: String,
        body: String,
    ): String = if (body.isEmpty()) title else "$title\n$body"

    private fun tablePlain(block: MdBlock.Table): String =
        buildString {
            append(block.headers.joinToString(" | ") { inlinesPlain(it) })
            for (row in block.rows) {
                append('\n')
                append(row.joinToString(" | ") { inlinesPlain(it) })
            }
        }
}

private class MarkdownBlockScanner(
    private val streaming: Boolean,
    private val footnotes: MutableList<FootnoteDef>?,
) {
    fun scan(
        lines: List<String>,
        depth: Int,
    ): List<MdBlock> {
        if (lines.isEmpty()) return emptyList()
        if (depth > MAX_BLOCK_DEPTH) return listOf(MdBlock.Paragraph(inlines(lines.joinToString("\n"))))
        val blocks = mutableListOf<MdBlock>()
        var i = 0
        while (i < lines.size) {
            if (lines[i].isBlank()) {
                i++
                continue
            }
            val (block, next) = readNextBlock(lines, i, depth)
            blocks.add(block)
            i = next
        }
        return blocks
    }

    private fun readNextBlock(
        lines: List<String>,
        i: Int,
        depth: Int,
    ): Pair<MdBlock, Int> {
        val line = lines[i]
        parseFenceOpen(line)?.let { return readCodeFence(lines, i, it) }
        if (i == lines.lastIndex && isPartialFenceLine(line)) {
            return MdBlock.Paragraph(listOf(MdInline.Text(line))) to (i + 1)
        }
        tryReadMathBlock(lines, i)?.let { return it }
        if (DETAILS_OPEN.containsMatchIn(line)) tryReadDetails(lines, i, depth)?.let { return it }
        val hLevel = headingLevel(line)
        if (hLevel > 0) return readHeading(line, hLevel) to (i + 1)
        if (isHorizontalRule(line)) return MdBlock.HorizontalRule to (i + 1)
        tryReadFootnote(lines, i)?.let { return it }
        if (isBlockQuote(line)) return readQuoteOrCallout(lines, i, depth)
        if (i + 1 < lines.size && line.contains('|') && isTableDelimiter(lines[i + 1])) {
            tryReadTable(lines, i)?.let { return it }
        }
        parseListMarker(line)?.let { return readList(lines, i, it, depth) }
        return readParagraphOrSetext(lines, i)
    }

    private fun readCodeFence(
        lines: List<String>,
        start: Int,
        open: FenceOpen,
    ): Pair<MdBlock.CodeFence, Int> {
        val code = StringBuilder()
        var first = true
        var closed = false
        var i = start + 1
        while (i < lines.size) {
            if (isFenceClose(lines[i], open.char, open.length)) {
                closed = true
                i++
                break
            }
            if (!first) code.append('\n')
            code.append(stripLeadingSpaces(lines[i], open.indent))
            first = false
            i++
        }
        return MdBlock.CodeFence(open.language, code.toString(), closed) to i
    }

    private fun tryReadMathBlock(
        lines: List<String>,
        start: Int,
    ): Pair<MdBlock.MathBlock, Int>? {
        val trimmed = lines[start].trim()
        return when {
            trimmed.startsWith("$$") -> readDelimitedMath(lines, start, "$$", "$$")
            trimmed.startsWith("\\[") -> readDelimitedMath(lines, start, "\\[", "\\]")
            else -> null
        }
    }

    private fun readDelimitedMath(
        lines: List<String>,
        start: Int,
        open: String,
        close: String,
    ): Pair<MdBlock.MathBlock, Int>? {
        val rest = lines[start].trim().removePrefix(open)
        val sameLineClose = rest.indexOf(close)
        if (sameLineClose >= 0) {
            if (rest.substring(sameLineClose + close.length).isNotBlank()) return null
            return MdBlock.MathBlock(rest.substring(0, sameLineClose).trim(), closed = true) to (start + 1)
        }
        val body = StringBuilder().apply { if (rest.isNotBlank()) append(rest) }
        var i = start + 1
        var closed = false
        while (i < lines.size) {
            val idx = lines[i].indexOf(close)
            if (idx >= 0) {
                val before = lines[i].substring(0, idx)
                if (before.isNotBlank()) appendLineTo(body, before)
                closed = true
                i++
                break
            }
            appendLineTo(body, lines[i])
            i++
        }
        return MdBlock.MathBlock(body.toString().trim(), closed) to i
    }

    private fun tryReadDetails(
        lines: List<String>,
        start: Int,
        depth: Int,
    ): Pair<MdBlock.Details, Int>? {
        val collected = mutableListOf<String>()
        val firstAfterOpen = lines[start].replaceFirst(DETAILS_OPEN, "").trim()
        val sameLineClose = DETAILS_CLOSE.find(firstAfterOpen)
        var i = start + 1
        var foundClose = false
        if (sameLineClose != null) {
            firstAfterOpen
                .substring(0, sameLineClose.range.first)
                .trim()
                .takeIf { it.isNotEmpty() }
                ?.let(collected::add)
            foundClose = true
        } else {
            firstAfterOpen.takeIf { it.isNotEmpty() }?.let(collected::add)
            val end = collectUntilDetailsClose(lines, i, collected)
            foundClose = end.second
            i = end.first
        }
        if (!foundClose && !streaming) return null
        return buildDetailsBlock(collected.joinToString("\n"), depth) to i
    }

    private fun collectUntilDetailsClose(
        lines: List<String>,
        start: Int,
        out: MutableList<String>,
    ): Pair<Int, Boolean> {
        var i = start
        while (i < lines.size) {
            val closeMatch = DETAILS_CLOSE.find(lines[i])
            if (closeMatch != null) {
                lines[i]
                    .substring(0, closeMatch.range.first)
                    .trim()
                    .takeIf { it.isNotEmpty() }
                    ?.let(out::add)
                return (i + 1) to true
            }
            out.add(lines[i])
            i++
        }
        return i to false
    }

    private fun buildDetailsBlock(
        joined: String,
        depth: Int,
    ): MdBlock.Details {
        val sumMatch = SUMMARY_TAG.find(joined)
        val summaryText =
            sumMatch
                ?.groupValues
                ?.get(1)
                ?.trim()
                .orEmpty()
        val bodyText =
            if (sumMatch != null) {
                (joined.substring(0, sumMatch.range.first) + joined.substring(sumMatch.range.last + 1)).trim()
            } else {
                joined.trim()
            }
        val bodyBlocks = if (bodyText.isEmpty()) emptyList() else scan(bodyText.split('\n'), depth + 1)
        return MdBlock.Details(inlines(summaryText), bodyBlocks)
    }

    private fun readHeading(
        line: String,
        level: Int,
    ): MdBlock.Heading = MdBlock.Heading(level, inlines(stripHeadingHashes(line.trimStart().substring(level).trimStart())))

    private fun tryReadFootnote(
        lines: List<String>,
        start: Int,
    ): Pair<MdBlock, Int>? {
        val match = FOOTNOTE_DEF.matchEntire(lines[start]) ?: return null
        if (footnotes == null) return null
        val id = match.groupValues[1]
        val body = StringBuilder(match.groupValues[2].trim())
        var i = start + 1
        while (i < lines.size && lines[i].startsWith("  ") && lines[i].isNotBlank()) {
            body.append(' ').append(lines[i].trim())
            i++
        }
        footnotes.add(FootnoteDef(id, inlines(body.toString())))
        return MdBlock.Paragraph(emptyList()) to i
    }

    private fun readQuoteOrCallout(
        lines: List<String>,
        start: Int,
        depth: Int,
    ): Pair<MdBlock, Int> {
        val quoteLines = mutableListOf<String>()
        var i = start
        while (i < lines.size && isBlockQuote(lines[i])) {
            quoteLines.add(stripQuotePrefix(lines[i]))
            i++
        }
        val header = quoteLines.firstOrNull()?.let { CALLOUT_HEADER.matchEntire(it.trim()) }
        val block =
            if (header != null) {
                val kind = parseCalloutKind(header.groupValues[1])
                val title = header.groupValues[2].trim().ifEmpty { null }
                MdBlock.Callout(kind, title, scan(quoteLines.drop(1), depth + 1))
            } else {
                MdBlock.BlockQuote(scan(quoteLines, depth + 1))
            }
        return block to i
    }

    private fun tryReadTable(
        lines: List<String>,
        start: Int,
    ): Pair<MdBlock.Table, Int>? {
        val headerLine = lines[start].trim()
        val delimLine = lines[start + 1].trim()
        val rawHeaders = splitTableCells(headerLine)
        val rawDelims = splitTableCells(delimLine)
        if (rawHeaders.isEmpty() || rawHeaders.size != rawDelims.size) return null
        if (rawHeaders.size == 1 && !(headerLine.startsWith('|') && delimLine.startsWith('|'))) return null
        val colCount = rawHeaders.size
        val rows = mutableListOf<List<List<MdInline>>>()
        var i = start + 2
        while (i < lines.size && lines[i].isNotBlank() && lines[i].contains('|')) {
            val cells = splitTableCells(lines[i])
            rows.add(List(colCount) { idx -> inlines(cells.getOrElse(idx) { "" }.trim()) })
            i++
        }
        val aligns = rawDelims.map(::parseTableAlign)
        val headers = rawHeaders.map { inlines(it.trim()) }
        return MdBlock.Table(headers, aligns, rows) to i
    }

    private fun readList(
        lines: List<String>,
        start: Int,
        first: ListMarker,
        depth: Int,
    ): Pair<MdBlock, Int> {
        val items = mutableListOf<MdListItem>()
        var i = start
        while (i < lines.size) {
            val marker = parseListMarker(lines[i]) ?: break
            if (marker.indent != first.indent || marker.ordered != first.ordered) break
            val (item, next) = readListItem(lines, i, marker, depth)
            items.add(item)
            i = next
        }
        val block = if (first.ordered) MdBlock.OrderedList(items, first.startNumber) else MdBlock.BulletList(items)
        return block to i
    }

    private fun readListItem(
        lines: List<String>,
        start: Int,
        marker: ListMarker,
        depth: Int,
    ): Pair<MdListItem, Int> {
        val task = TASK_PREFIX.matchEntire(marker.content)
        val checked = task?.let { it.groupValues[1].equals("x", ignoreCase = true) }
        val itemLines = mutableListOf(task?.groupValues?.get(2) ?: marker.content)
        val minCont = (marker.indent + 2).coerceAtLeast(marker.contentIndent)
        var i = start + 1
        var activeFence = parseFenceOpen(itemLines[0])
        while (i < lines.size) {
            val next = lines[i]
            if (activeFence != null) {
                val stripped = stripIndent(next, marker.contentIndent)
                itemLines.add(stripped)
                if (isFenceClose(stripped, activeFence.char, activeFence.length)) activeFence = null
                i++
                continue
            }
            if (!shouldContinueListItem(lines, i, marker, minCont, itemLines.last())) break
            val preserved = preserveListItemLine(next, marker)
            activeFence = parseFenceOpen(preserved)
            itemLines.add(preserved)
            i++
        }
        return MdListItem(scan(itemLines, depth + 1), checked) to i
    }

    private fun shouldContinueListItem(
        lines: List<String>,
        i: Int,
        marker: ListMarker,
        minCont: Int,
        lastLine: String,
    ): Boolean {
        val next = lines[i]
        if (next.isBlank()) {
            var look = i + 1
            while (look < lines.size && lines[look].isBlank()) look++
            return look < lines.size && indentWidth(lines[look]) >= minCont
        }
        val nextIndent = indentWidth(next)
        val nextMarker = parseListMarker(next)
        if (nextMarker != null && nextMarker.indent == marker.indent) return false
        if (nextIndent > marker.indent) return true
        if (startsOtherBlock(lines, i)) return false
        return lastLine.isNotBlank() && nextMarker == null
    }

    private fun preserveListItemLine(
        line: String,
        marker: ListMarker,
    ): String {
        if (line.isBlank()) return ""
        val nextIndent = indentWidth(line)
        val nextMarker = parseListMarker(line)
        return if (nextIndent > marker.indent) {
            val drop = if (nextMarker != null) minOf(marker.indent + 2, marker.contentIndent) else minOf(nextIndent, marker.contentIndent)
            stripIndent(line, drop)
        } else {
            line.trimStart()
        }
    }

    private fun readParagraphOrSetext(
        lines: List<String>,
        start: Int,
    ): Pair<MdBlock, Int> {
        val paraLines = mutableListOf(lines[start])
        var i = start + 1
        var setextLevel = 0
        while (i < lines.size && lines[i].isNotBlank()) {
            val sLevel = setextHeadingLevel(lines[i])
            if (sLevel > 0) {
                setextLevel = sLevel
                i++
                break
            }
            if (startsOtherBlock(lines, i)) break
            paraLines.add(lines[i])
            i++
        }
        val parsed = inlines(joinParagraphLines(paraLines))
        val block = if (setextLevel > 0) MdBlock.Heading(setextLevel, parsed) else MdBlock.Paragraph(parsed)
        return block to i
    }

    private fun startsOtherBlock(
        lines: List<String>,
        i: Int,
    ): Boolean {
        val line = lines[i]
        return parseFenceOpen(line) != null ||
            (i == lines.lastIndex && isPartialFenceLine(line)) ||
            line.trimStart().startsWith("$$") ||
            line.trimStart().startsWith("\\[") ||
            DETAILS_OPEN.containsMatchIn(line) ||
            headingLevel(line) > 0 ||
            isHorizontalRule(line) ||
            isBlockQuote(line) ||
            FOOTNOTE_DEF.matches(line) ||
            (i + 1 < lines.size && line.contains('|') && isTableDelimiter(lines[i + 1])) ||
            parseListMarker(line) != null
    }

    private fun inlines(text: String): List<MdInline> = MarkdownParser.parseInlines(text, streaming)
}

private data class FenceOpen(
    val indent: Int,
    val char: Char,
    val length: Int,
    val language: String,
)

private data class ListMarker(
    val indent: Int,
    val ordered: Boolean,
    val startNumber: Int,
    val content: String,
    val contentIndent: Int,
)

private const val MAX_BLOCK_DEPTH = 6
private val BULLET_PREFIX = Regex("""^[-*+]\s+""")
private val ORDERED_PREFIX = Regex("""^(\d+)[.)]\s+""")
private val TASK_PREFIX = Regex("""^\[([ xX])]\s*(.*)$""")
private val FOOTNOTE_DEF = Regex("""^\[\^([A-Za-z0-9_-]{1,24})]:\s*(.*)$""")
private val CALLOUT_HEADER = Regex("""^\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\s*(.*)$""", RegexOption.IGNORE_CASE)
private val TABLE_DELIM_CELL = Regex("""^:?-{1,}:?$""")
private val HR_TAG = Regex("""^<hr\s*/?>$""", RegexOption.IGNORE_CASE)
private val DETAILS_OPEN = Regex("""^\s*<details(?:\s[^>]*)?>""", RegexOption.IGNORE_CASE)
private val DETAILS_CLOSE = Regex("""</details\s*>""", RegexOption.IGNORE_CASE)
private val SUMMARY_TAG = Regex("""<summary[^>]*>(.*?)</summary>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

private fun appendLineTo(
    sb: StringBuilder,
    line: String,
) {
    if (sb.isNotEmpty()) sb.append('\n')
    sb.append(line)
}

private fun parseFenceOpen(line: String): FenceOpen? {
    val indent = countLeadingSpaces(line, max = 4)
    if (indent > 3 || indent >= line.length) return null
    val ch = line[indent]
    if (ch != '`' && ch != '~') return null
    var len = 0
    while (indent + len < line.length && line[indent + len] == ch) len++
    if (len < 3) return null
    val info = line.substring(indent + len).trim()
    return if (ch == '`' && info.contains('`')) null else FenceOpen(indent, ch, len, info)
}

private fun isFenceClose(
    line: String,
    fenceChar: Char,
    minLen: Int,
): Boolean {
    val indent = countLeadingSpaces(line, max = 4)
    if (indent > 3 || indent >= line.length || line[indent] != fenceChar) return false
    var len = 0
    while (indent + len < line.length && line[indent + len] == fenceChar) len++
    return len >= minLen && line.substring(indent + len).isBlank()
}

private fun isPartialFenceLine(line: String): Boolean {
    val indent = countLeadingSpaces(line, max = 4)
    if (indent > 3) return false
    var ticks = 0
    while (indent + ticks < line.length && line[indent + ticks] == '`') ticks++
    return ticks in 1..2 && line.substring(indent + ticks).all { it.isLetterOrDigit() || it in "_+#.-" }
}

private fun headingLevel(line: String): Int {
    val indent = countLeadingSpaces(line, max = 4)
    if (indent > 3) return 0
    var n = 0
    while (indent + n < line.length && line[indent + n] == '#') n++
    val after = indent + n
    return if (n in 1..6 && (after == line.length || line[after] == ' ' || line[after] == '\t')) n else 0
}

private fun stripHeadingHashes(content: String): String {
    val trimmed = content.trimEnd()
    var end = trimmed.length
    while (end > 0 && trimmed[end - 1] == '#') end--
    return if (end < trimmed.length && (end == 0 || trimmed[end - 1] == ' ' || trimmed[end - 1] == '\t')) {
        trimmed.substring(0, end).trimEnd()
    } else {
        trimmed
    }
}

private fun setextHeadingLevel(line: String): Int {
    val t = line.trim()
    return when {
        t.length < 2 -> 0
        t.all { it == '=' } -> 1
        t.all { it == '-' } -> 2
        else -> 0
    }
}

private fun isHorizontalRule(line: String): Boolean {
    val t = line.trim()
    if (HR_TAG.matches(t)) return true
    if (t.length < 3 || t[0] !in "-*_") return false
    val ch = t[0]
    return t.all { it == ch || it == ' ' || it == '\t' } && t.count { it == ch } >= 3
}

private fun isBlockQuote(line: String): Boolean {
    val indent = countLeadingSpaces(line, max = 4)
    return indent <= 3 && indent < line.length && line[indent] == '>'
}

private fun stripQuotePrefix(line: String): String {
    val indent = countLeadingSpaces(line, max = 4)
    val after = if (indent <= 3 && indent < line.length && line[indent] == '>') indent + 1 else indent
    return if (after < line.length && line[after] == ' ') line.substring(after + 1) else line.substring(after)
}

private fun parseCalloutKind(raw: String): CalloutKind =
    when (raw.uppercase(Locale.ROOT)) {
        "TIP" -> CalloutKind.TIP
        "IMPORTANT" -> CalloutKind.IMPORTANT
        "WARNING" -> CalloutKind.WARNING
        "CAUTION" -> CalloutKind.CAUTION
        else -> CalloutKind.NOTE
    }

private fun isTableDelimiter(line: String): Boolean {
    val trimmed = line.trim()
    if (!trimmed.contains('|')) return false
    val cells = splitTableCells(trimmed)
    return cells.isNotEmpty() && cells.all { TABLE_DELIM_CELL.matches(it.trim()) }
}

private fun parseTableAlign(cell: String): TableAlign {
    val t = cell.trim()
    return when {
        t.startsWith(':') && t.endsWith(':') -> TableAlign.CENTER
        t.endsWith(':') -> TableAlign.RIGHT
        else -> TableAlign.LEFT
    }
}

private fun splitTableCells(line: String): List<String> {
    var s = line.trim()
    if (s.startsWith('|')) s = s.substring(1)
    if (s.endsWith('|') && !s.endsWith("\\|")) s = s.dropLast(1)
    val cells = mutableListOf<String>()
    val cur = StringBuilder()
    var i = 0
    var inCodeLen = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '\\' && i + 1 < s.length && s[i + 1] == '|') {
            cur.append('|')
            i += 2
        } else if (c == '`') {
            var run = 0
            while (i + run < s.length && s[i + run] == '`') run++
            inCodeLen =
                if (inCodeLen == 0) {
                    run
                } else if (inCodeLen == run) {
                    0
                } else {
                    inCodeLen
                }
            cur.append(s, i, i + run)
            i += run
        } else if (c == '|' && inCodeLen == 0) {
            cells.add(cur.toString())
            cur.clear()
            i++
        } else {
            cur.append(c)
            i++
        }
    }
    cells.add(cur.toString())
    return cells
}

private fun joinParagraphLines(lines: List<String>): String {
    if (lines.size == 1) return lines[0].trimEnd()
    return buildString {
        lines.forEachIndexed { idx, raw ->
            if (idx == lines.lastIndex) {
                append(raw.trim())
            } else {
                val hardBreak = raw.endsWith("  ") || raw.endsWith("\\")
                val cleaned = if (raw.endsWith("\\")) raw.dropLast(1).trim() else raw.trim()
                append(cleaned)
                val keepNewline = hardBreak || isBoxTableLine(raw) || isBoxTableLine(lines[idx + 1])
                append(if (keepNewline) '\n' else ' ')
            }
        }
    }
}

private fun isBoxTableLine(line: String): Boolean {
    val t = line.trim()
    val isPipe = t.startsWith('|') || t.endsWith('|') || t.count { it == '|' } >= 2
    val isBox = t.startsWith('+') && t.endsWith('+') && t.contains('-')
    return t.isNotEmpty() && (isPipe || isBox)
}

private fun parseListMarker(line: String): ListMarker? {
    val indent = indentWidth(line)
    val trimmed = line.trimStart(' ', '\t')
    if (trimmed.length < 2) return null
    BULLET_PREFIX.find(trimmed)?.let {
        return ListMarker(
            indent,
            ordered = false,
            startNumber = 1,
            content = trimmed.substring(it.range.last + 1),
            contentIndent =
                indent + it.value.length,
        )
    }
    ORDERED_PREFIX.find(trimmed)?.let {
        val num = it.groupValues[1].toIntOrNull() ?: 1
        return ListMarker(
            indent,
            ordered = true,
            startNumber = num,
            content = trimmed.substring(it.range.last + 1),
            contentIndent =
                indent + it.value.length,
        )
    }
    return null
}

private fun countLeadingSpaces(
    line: String,
    max: Int,
): Int {
    var n = 0
    while (n < line.length && n < max && line[n] == ' ') n++
    return n
}

private fun stripLeadingSpaces(
    line: String,
    count: Int,
): String {
    var strip = 0
    while (strip < count && strip < line.length && line[strip] == ' ') strip++
    return if (strip == 0) line else line.substring(strip)
}

private fun indentWidth(line: String): Int {
    var w = 0
    for (c in line) {
        when (c) {
            ' ' -> w++
            '\t' -> w += 2
            else -> return w
        }
    }
    return w
}

private fun stripIndent(
    line: String,
    columns: Int,
): String {
    var removed = 0
    var idx = 0
    while (idx < line.length && removed < columns) {
        when (line[idx]) {
            ' ' -> {
                removed++
                idx++
            }
            '\t' -> {
                removed += 2
                idx++
            }
            else -> break
        }
    }
    return line.substring(idx)
}
