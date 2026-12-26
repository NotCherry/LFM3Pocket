package com.notcherry.lfm3pocket

import java.util.Locale

/**
 * In-house mobile-first block Markdown parser (U07 rework).
 * Zero external dependencies (no Markwon / WebView), pure Kotlin, bounded recursion, O(N)-safe.
 *
 * Supports:
 * - Headings (ATX #..###### with trailing # stripping, Setext === / ---)
 * - Paragraphs with hard line breaks (trailing 2+ spaces, trailing \, <br>)
 * - Fenced code blocks (3+ backticks or tildes, language info string, nested fences, streaming unclosed)
 * - GFM pipe tables (alignments, escaped pipes, pipes inside inline code, streaming partial rows)
 * - Nested bullet & ordered lists (start index preserved, task checkboxes [ ]/[x], continuation blocks)
 * - Blockquotes & GitHub/Obsidian callouts ([!NOTE]/[TIP]/[IMPORTANT]/[WARNING]/[CAUTION])
 * - Display math ($$...$$, \[...\]) & currency-safe inline math ($...$, \(...\))
 * - Collapsible <details><summary>...</summary>...</details>
 * - Horizontal rules (---, ***, ___, <hr>)
 * - Footnote references [^id] & definitions [^id]: text
 * - Bold, italic (word-boundary safe for snake_case), bold+italic, strikethrough, underline, highlight,
 *   superscript/subscript, <kbd>, multi-backtick inline code, backslash escapes, HTML entities
 * - Links with formatted labels & balanced-paren URLs, autolinks, safe scheme sanitization, images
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
    data class Text(val value: String) : MdInline()
    object LineBreak : MdInline()
    data class Bold(val children: List<MdInline>) : MdInline()
    data class Italic(val children: List<MdInline>) : MdInline()
    data class BoldItalic(val children: List<MdInline>) : MdInline()
    data class Strikethrough(val children: List<MdInline>) : MdInline()
    data class Underline(val children: List<MdInline>) : MdInline()
    data class Highlight(val children: List<MdInline>) : MdInline()
    data class Superscript(val text: String) : MdInline()
    data class Subscript(val text: String) : MdInline()
    data class Kbd(val label: String) : MdInline()
    data class Code(val value: String) : MdInline()
    data class Math(val latex: String) : MdInline()
    data class Link(
        val text: String,
        val url: String,
        val labelInlines: List<MdInline> = listOf(Text(text)),
    ) : MdInline()
    data class Image(val alt: String, val url: String) : MdInline()
    data class FootnoteRef(val id: String) : MdInline()
}

sealed class MdBlock {
    data class Paragraph(val inlines: List<MdInline>) : MdBlock()
    data class Heading(val level: Int, val inlines: List<MdInline>) : MdBlock()
    data class BulletList(val items: List<MdListItem>) : MdBlock()
    data class OrderedList(val items: List<MdListItem>, val start: Int = 1) : MdBlock()
    data class CodeFence(val language: String, val code: String, val closed: Boolean = true) : MdBlock()
    data class BlockQuote(val blocks: List<MdBlock>) : MdBlock()
    data class Callout(val kind: CalloutKind, val title: String?, val blocks: List<MdBlock>) : MdBlock()
    data class Table(
        val headers: List<List<MdInline>>,
        val alignments: List<TableAlign>,
        val rows: List<List<List<MdInline>>>,
    ) : MdBlock()
    data class MathBlock(val latex: String, val closed: Boolean = true) : MdBlock()
    object HorizontalRule : MdBlock()
    data class Details(val summary: List<MdInline>, val blocks: List<MdBlock>) : MdBlock()
    data class Footnotes(val definitions: List<FootnoteDef>) : MdBlock()
}

object MarkdownParser {
    private const val MAX_BLOCK_DEPTH = 6
    private const val MAX_INLINE_DEPTH = 8
    private val ALLOWED_SCHEMES = arrayOf("http://", "https://", "mailto:", "tel:")

    fun parse(source: String, streaming: Boolean = false): List<MdBlock> {
        return try {
            val normalized = source.replace("\r\n", "\n").replace('\r', '\n')
            if (normalized.isEmpty()) return emptyList()
            val footnotes = mutableListOf<FootnoteDef>()
            val blocks = parseBlocks(normalized.split('\n'), depth = 0, streaming = streaming, footnotes = footnotes)
            if (footnotes.isEmpty()) blocks else blocks + MdBlock.Footnotes(footnotes)
        } catch (_: Exception) {
            listOf(MdBlock.Paragraph(listOf(MdInline.Text(source))))
        }
    }

    /** Backwards-compatible JVM overload for callers passing no streaming flag. */
    fun parse(source: String): List<MdBlock> = parse(source, streaming = false)

    /**
     * Validates a link URL against an allowlist of safe schemes.
     * Returns trimmed URL or null if unsafe/malformed.
     */
    fun sanitizeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        for (c in trimmed) {
            if (c.code <= 0x20 || c.code == 0x7F) return null
        }
        val lower = trimmed.lowercase(Locale.ROOT)
        return if (ALLOWED_SCHEMES.any { lower.startsWith(it) }) trimmed else null
    }

    /** Flatten blocks to plain text (JVM assertions / fallbacks / accessibility). */
    fun plainText(blocks: List<MdBlock>): String {
        return blocks.joinToString("\n") { block ->
            when (block) {
                is MdBlock.Paragraph -> inlinesPlain(block.inlines)
                is MdBlock.Heading -> inlinesPlain(block.inlines)
                is MdBlock.BulletList -> block.items.joinToString("\n") { item ->
                    val prefix = when (item.checked) {
                        true -> "☑ "
                        false -> "☐ "
                        null -> "• "
                    }
                    prefix + plainText(item.blocks)
                }
                is MdBlock.OrderedList -> block.items.mapIndexed { i, item ->
                    "${block.start + i}. ${plainText(item.blocks)}"
                }.joinToString("\n")
                is MdBlock.CodeFence -> block.code
                is MdBlock.BlockQuote -> plainText(block.blocks)
                is MdBlock.Callout -> {
                    val header = block.title ?: block.kind.name
                    val body = plainText(block.blocks)
                    if (body.isEmpty()) header else "$header\n$body"
                }
                is MdBlock.Table -> buildString {
                    append(block.headers.joinToString(" | ") { inlinesPlain(it) })
                    for (row in block.rows) {
                        append('\n')
                        append(row.joinToString(" | ") { inlinesPlain(it) })
                    }
                }
                is MdBlock.MathBlock -> MathFormatter.toPlainUnicode(block.latex)
                is MdBlock.HorizontalRule -> "---"
                is MdBlock.Details -> {
                    val sum = inlinesPlain(block.summary)
                    val body = plainText(block.blocks)
                    if (body.isEmpty()) sum else "$sum\n$body"
                }
                is MdBlock.Footnotes -> block.definitions.joinToString("\n") { "[${it.id}] ${inlinesPlain(it.inlines)}" }
            }
        }
    }

    fun inlinesPlain(inlines: List<MdInline>): String = buildString {
        for (inline in inlines) {
            when (inline) {
                is MdInline.Text -> append(inline.value)
                is MdInline.LineBreak -> append('\n')
                is MdInline.Bold -> append(inlinesPlain(inline.children))
                is MdInline.Italic -> append(inlinesPlain(inline.children))
                is MdInline.BoldItalic -> append(inlinesPlain(inline.children))
                is MdInline.Strikethrough -> append(inlinesPlain(inline.children))
                is MdInline.Underline -> append(inlinesPlain(inline.children))
                is MdInline.Highlight -> append(inlinesPlain(inline.children))
                is MdInline.Superscript -> append(inline.text)
                is MdInline.Subscript -> append(inline.text)
                is MdInline.Kbd -> append(inline.label)
                is MdInline.Code -> append(inline.value)
                is MdInline.Math -> append(MathFormatter.toPlainUnicode(inline.latex))
                is MdInline.Link -> append(inlinesPlain(inline.labelInlines))
                is MdInline.Image -> append(inline.alt.ifBlank { inline.url })
                is MdInline.FootnoteRef -> append("[").append(inline.id).append("]")
            }
        }
    }

    private fun parseBlocks(
        lines: List<String>,
        depth: Int,
        streaming: Boolean,
        footnotes: MutableList<FootnoteDef>?,
    ): List<MdBlock> {
        if (lines.isEmpty()) return emptyList()
        if (depth > MAX_BLOCK_DEPTH) {
            return listOf(MdBlock.Paragraph(parseInlines(lines.joinToString("\n"), streaming)))
        }
        val blocks = mutableListOf<MdBlock>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank()) {
                i++
                continue
            }

            // 1. Fenced code block (3+ backticks or tildes, up to 3 leading spaces)
            val fence = parseFenceOpen(line)
            if (fence != null) {
                val (fenceChar, fenceLen, language) = fence
                val code = StringBuilder()
                var firstLine = true
                var closed = false
                i++
                while (i < lines.size) {
                    if (isFenceClose(lines[i], fenceChar, fenceLen)) {
                        closed = true
                        i++
                        break
                    }
                    if (!firstLine) code.append('\n')
                    code.append(lines[i])
                    firstLine = false
                    i++
                }
                blocks.add(MdBlock.CodeFence(language, code.toString(), closed))
                continue
            }

            // 2. Display math block ($$...$$ or \[...\])
            val mathResult = tryParseMathBlock(lines, i)
            if (mathResult != null) {
                blocks.add(mathResult.first)
                i = mathResult.second
                continue
            }

            // 3. Collapsible <details> block
            if (DETAILS_OPEN.containsMatchIn(line)) {
                val detailsResult = tryParseDetails(lines, i, depth, streaming, footnotes)
                if (detailsResult != null) {
                    blocks.add(detailsResult.first)
                    i = detailsResult.second
                    continue
                }
            }

            // 4. ATX Heading (#..######)
            val hLevel = headingLevel(line)
            if (hLevel > 0) {
                val stripped = stripHeadingHashes(line.trimStart().substring(hLevel).trimStart())
                blocks.add(MdBlock.Heading(hLevel, parseInlines(stripped, streaming)))
                i++
                continue
            }

            // 5. Horizontal rule (---, ***, ___, <hr>)
            if (isHorizontalRule(line)) {
                blocks.add(MdBlock.HorizontalRule)
                i++
                continue
            }

            // 6. Footnote definition [^id]: text
            val fnMatch = FOOTNOTE_DEF.matchEntire(line)
            if (fnMatch != null && footnotes != null) {
                val id = fnMatch.groupValues[1]
                val body = StringBuilder(fnMatch.groupValues[2].trim())
                i++
                while (i < lines.size && lines[i].startsWith("  ") && lines[i].isNotBlank()) {
                    body.append(' ').append(lines[i].trim())
                    i++
                }
                footnotes.add(FootnoteDef(id, parseInlines(body.toString(), streaming)))
                continue
            }

            // 7. Blockquote / GitHub Callout (>)
            if (isBlockQuote(line)) {
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && isBlockQuote(lines[i])) {
                    quoteLines.add(stripQuotePrefix(lines[i]))
                    i++
                }
                blocks.add(parseQuoteOrCallout(quoteLines, depth + 1, streaming, footnotes))
                continue
            }

            // 8. GFM Pipe Table
            if (i + 1 < lines.size && line.contains('|') && isTableDelimiter(lines[i + 1])) {
                val tableResult = parseTable(lines, i, streaming)
                if (tableResult != null) {
                    blocks.add(tableResult.first)
                    i = tableResult.second
                    continue
                }
            }

            // 9. Bullet / Ordered List (with nesting, task lists, continuation blocks)
            val listMarker = parseListMarker(line)
            if (listMarker != null) {
                val listResult = parseList(lines, i, listMarker.indent, listMarker.ordered, depth, streaming, footnotes)
                blocks.add(listResult.first)
                i = listResult.second
                continue
            }

            // 10. Paragraph (also detects Setext heading === / --- on next line)
            val paraLines = mutableListOf<String>()
            paraLines.add(line)
            i++
            var setextLevel = 0
            while (i < lines.size) {
                val next = lines[i]
                if (next.isBlank()) break
                val sLevel = setextHeadingLevel(next)
                if (sLevel > 0) {
                    setextLevel = sLevel
                    i++
                    break
                }
                if (parseFenceOpen(next) != null ||
                    startsMathBlock(next) ||
                    DETAILS_OPEN.containsMatchIn(next) ||
                    headingLevel(next) > 0 ||
                    isHorizontalRule(next) ||
                    isBlockQuote(next) ||
                    FOOTNOTE_DEF.matches(next) ||
                    (i + 1 < lines.size && next.contains('|') && isTableDelimiter(lines[i + 1])) ||
                    parseListMarker(next) != null
                ) {
                    break
                }
                paraLines.add(next)
                i++
            }
            val joined = joinParagraphLines(paraLines)
            val inlines = parseInlines(joined, streaming)
            if (setextLevel > 0) {
                blocks.add(MdBlock.Heading(setextLevel, inlines))
            } else {
                blocks.add(MdBlock.Paragraph(inlines))
            }
        }
        return blocks
    }

    private fun joinParagraphLines(lines: List<String>): String {
        if (lines.size == 1) return lines[0].trimEnd()
        val sb = StringBuilder()
        for (idx in lines.indices) {
            val raw = lines[idx]
            val isLast = idx == lines.lastIndex
            if (isLast) {
                sb.append(raw.trim())
            } else {
                val hasHardBreak = raw.endsWith("  ") || raw.endsWith("\\")
                val cleaned = if (raw.endsWith("\\")) raw.dropLast(1).trim() else raw.trim()
                sb.append(cleaned)
                if (hasHardBreak) sb.append('\n') else sb.append(' ')
            }
        }
        return sb.toString()
    }

    // ---- Code Fences ----

    private data class FenceOpen(val char: Char, val length: Int, val language: String)

    private fun parseFenceOpen(line: String): FenceOpen? {
        var indent = 0
        while (indent < line.length && line[indent] == ' ' && indent < 3) indent++
        if (indent >= line.length) return null
        val ch = line[indent]
        if (ch != '`' && ch != '~') return null
        var len = 0
        while (indent + len < line.length && line[indent + len] == ch) len++
        if (len < 3) return null
        val info = line.substring(indent + len).trim()
        // Backtick info strings cannot contain backticks (otherwise it's inline code).
        if (ch == '`' && info.contains('`')) return null
        return FenceOpen(ch, len, info)
    }

    private fun isFenceClose(line: String, fenceChar: Char, minLen: Int): Boolean {
        var indent = 0
        while (indent < line.length && line[indent] == ' ' && indent < 3) indent++
        if (indent >= line.length || line[indent] != fenceChar) return false
        var len = 0
        while (indent + len < line.length && line[indent + len] == fenceChar) len++
        if (len < minLen) return false
        return line.substring(indent + len).isBlank()
    }

    // ---- Display Math Blocks ----

    private fun startsMathBlock(line: String): Boolean {
        val t = line.trimStart()
        return t.startsWith("$$") || t.startsWith("\\[")
    }

    private fun tryParseMathBlock(lines: List<String>, start: Int): Pair<MdBlock.MathBlock, Int>? {
        val trimmed = lines[start].trim()
        if (trimmed.startsWith("$$")) {
            val rest = trimmed.removePrefix("$$")
            if (rest.isNotEmpty()) {
                val closeIdx = rest.indexOf("$$")
                if (closeIdx >= 0) {
                    val after = rest.substring(closeIdx + 2)
                    if (after.isBlank()) {
                        val latex = rest.substring(0, closeIdx).trim()
                        return MdBlock.MathBlock(latex, closed = true) to (start + 1)
                    }
                    return null
                }
            }
            val body = StringBuilder()
            if (rest.isNotBlank()) body.append(rest)
            var i = start + 1
            var closed = false
            while (i < lines.size) {
                val t = lines[i].trim()
                val closeIdx = t.indexOf("$$")
                if (closeIdx >= 0) {
                    val before = t.substring(0, closeIdx)
                    if (before.isNotBlank()) {
                        if (body.isNotEmpty()) body.append('\n')
                        body.append(before)
                    }
                    closed = true
                    i++
                    break
                }
                if (body.isNotEmpty()) body.append('\n')
                body.append(lines[i])
                i++
            }
            return MdBlock.MathBlock(body.toString().trim(), closed) to i
        }
        if (trimmed.startsWith("\\[")) {
            val rest = trimmed.removePrefix("\\[")
            val closeIdx = rest.indexOf("\\]")
            if (closeIdx >= 0 && rest.substring(closeIdx + 2).isBlank()) {
                return MdBlock.MathBlock(rest.substring(0, closeIdx).trim(), closed = true) to (start + 1)
            }
            val body = StringBuilder()
            if (rest.isNotBlank()) body.append(rest)
            var i = start + 1
            var closed = false
            while (i < lines.size) {
                val line = lines[i]
                val cIdx = line.indexOf("\\]")
                if (cIdx >= 0) {
                    val before = line.substring(0, cIdx)
                    if (before.isNotBlank()) {
                        if (body.isNotEmpty()) body.append('\n')
                        body.append(before)
                    }
                    closed = true
                    i++
                    break
                }
                if (body.isNotEmpty()) body.append('\n')
                body.append(line)
                i++
            }
            return MdBlock.MathBlock(body.toString().trim(), closed) to i
        }
        return null
    }

    // ---- <details> Blocks ----

    private fun tryParseDetails(
        lines: List<String>,
        start: Int,
        depth: Int,
        streaming: Boolean,
        footnotes: MutableList<FootnoteDef>?,
    ): Pair<MdBlock.Details, Int>? {
        val collected = mutableListOf<String>()
        var i = start
        var foundClose = false
        val firstAfterOpen = lines[i].replaceFirst(DETAILS_OPEN, "").trim()
        val sameLineClose = DETAILS_CLOSE.find(firstAfterOpen)
        if (sameLineClose != null) {
            val before = firstAfterOpen.substring(0, sameLineClose.range.first).trim()
            if (before.isNotEmpty()) collected.add(before)
            foundClose = true
            i++
        } else {
            if (firstAfterOpen.isNotEmpty()) collected.add(firstAfterOpen)
            i++
            while (i < lines.size) {
                val closeMatch = DETAILS_CLOSE.find(lines[i])
                if (closeMatch != null) {
                    val before = lines[i].substring(0, closeMatch.range.first).trim()
                    if (before.isNotEmpty()) collected.add(before)
                    foundClose = true
                    i++
                    break
                }
                collected.add(lines[i])
                i++
            }
        }
        if (!foundClose && !streaming) return null
        val joined = collected.joinToString("\n")
        val sumMatch = SUMMARY_TAG.find(joined)
        val summaryText = sumMatch?.groupValues?.get(1)?.trim().orEmpty()
        val bodyText = if (sumMatch != null) {
            (joined.substring(0, sumMatch.range.first) + joined.substring(sumMatch.range.last + 1)).trim()
        } else {
            joined.trim()
        }
        val bodyBlocks = if (bodyText.isEmpty()) emptyList() else {
            parseBlocks(bodyText.split('\n'), depth + 1, streaming, footnotes)
        }
        return MdBlock.Details(parseInlines(summaryText, streaming), bodyBlocks) to i
    }

    // ---- Headings & Rules ----

    private fun headingLevel(line: String): Int {
        var indent = 0
        while (indent < line.length && line[indent] == ' ' && indent < 3) indent++
        var n = 0
        while (indent + n < line.length && line[indent + n] == '#') n++
        if (n in 1..6 && (indent + n == line.length || line[indent + n] == ' ' || line[indent + n] == '\t')) {
            return n
        }
        return 0
    }

    private fun stripHeadingHashes(content: String): String {
        val trimmed = content.trimEnd()
        var end = trimmed.length
        while (end > 0 && trimmed[end - 1] == '#') end--
        if (end < trimmed.length && (end == 0 || trimmed[end - 1] == ' ' || trimmed[end - 1] == '\t')) {
            return trimmed.substring(0, end).trimEnd()
        }
        return trimmed
    }

    private fun setextHeadingLevel(line: String): Int {
        val t = line.trim()
        if (t.length < 2) return 0
        return when {
            t.all { it == '=' } -> 1
            t.all { it == '-' } -> 2
            else -> 0
        }
    }

    private fun isHorizontalRule(line: String): Boolean {
        val t = line.trim()
        if (HR_TAG.matches(t)) return true
        if (t.length < 3) return false
        val ch = t[0]
        if (ch != '-' && ch != '*' && ch != '_') return false
        var count = 0
        for (c in t) {
            if (c == ch) count++
            else if (c != ' ' && c != '\t') return false
        }
        return count >= 3
    }

    // ---- Blockquotes & Callouts ----

    private fun isBlockQuote(line: String): Boolean {
        var indent = 0
        while (indent < line.length && line[indent] == ' ' && indent < 3) indent++
        return indent < line.length && line[indent] == '>'
    }

    private fun stripQuotePrefix(line: String): String {
        var indent = 0
        while (indent < line.length && line[indent] == ' ' && indent < 3) indent++
        val after = if (indent < line.length && line[indent] == '>') indent + 1 else indent
        return if (after < line.length && line[after] == ' ') line.substring(after + 1) else line.substring(after)
    }

    private fun parseQuoteOrCallout(
        quoteLines: List<String>,
        depth: Int,
        streaming: Boolean,
        footnotes: MutableList<FootnoteDef>?,
    ): MdBlock {
        if (quoteLines.isNotEmpty()) {
            val match = CALLOUT_HEADER.matchEntire(quoteLines[0].trim())
            if (match != null) {
                val kind = when (match.groupValues[1].uppercase(Locale.ROOT)) {
                    "TIP" -> CalloutKind.TIP
                    "IMPORTANT" -> CalloutKind.IMPORTANT
                    "WARNING" -> CalloutKind.WARNING
                    "CAUTION" -> CalloutKind.CAUTION
                    else -> CalloutKind.NOTE
                }
                val customTitle = match.groupValues[2].trim().ifEmpty { null }
                val bodyLines = quoteLines.drop(1)
                val inner = parseBlocks(bodyLines, depth, streaming, footnotes)
                return MdBlock.Callout(kind, customTitle, inner)
            }
        }
        return MdBlock.BlockQuote(parseBlocks(quoteLines, depth, streaming, footnotes))
    }

    // ---- GFM Pipe Tables ----

    private fun isTableDelimiter(line: String): Boolean {
        val trimmed = line.trim()
        if (!trimmed.contains('|')) return false
        val cells = splitTableCells(trimmed)
        if (cells.isEmpty()) return false
        var valid = 0
        for (cell in cells) {
            val t = cell.trim()
            if (t.isEmpty()) return false
            if (!TABLE_DELIM_CELL.matches(t)) return false
            valid++
        }
        return valid > 0
    }

    private fun parseTableAlign(cell: String): TableAlign {
        val t = cell.trim()
        val left = t.startsWith(':')
        val right = t.endsWith(':')
        return when {
            left && right -> TableAlign.CENTER
            right -> TableAlign.RIGHT
            else -> TableAlign.LEFT
        }
    }

    private fun parseTable(lines: List<String>, start: Int, streaming: Boolean): Pair<MdBlock.Table, Int>? {
        val headerLine = lines[start].trim()
        val delimLine = lines[start + 1].trim()
        val rawHeaders = splitTableCells(headerLine)
        val rawDelims = splitTableCells(delimLine)
        if (rawHeaders.isEmpty() || rawDelims.isEmpty()) return null
        if (rawHeaders.size != rawDelims.size) return null
        if (rawHeaders.size == 1 && !(headerLine.startsWith('|') && delimLine.startsWith('|'))) return null
        val colCount = rawHeaders.size
        val alignments = List(colCount) { idx ->
            parseTableAlign(rawDelims[idx])
        }
        val headers = rawHeaders.map { parseInlines(it.trim(), streaming) }
        val rows = mutableListOf<List<List<MdInline>>>()
        var i = start + 2
        while (i < lines.size) {
            val rowLine = lines[i]
            if (rowLine.isBlank()) break
            if (!rowLine.contains('|')) break
            val cells = splitTableCells(rowLine)
            val normalized = List(colCount) { idx ->
                val raw = if (idx < cells.size) cells[idx].trim() else ""
                parseInlines(raw, streaming)
            }
            rows.add(normalized)
            i++
        }
        return MdBlock.Table(headers, alignments, rows) to i
    }

    private fun splitTableCells(line: String): List<String> {
        var s = line.trim()
        if (s.startsWith('|')) s = s.substring(1)
        if (s.endsWith('|') && !s.endsWith("\\|")) s = s.dropLast(1)
        val cells = mutableListOf<String>()
        val cur = StringBuilder()
        var i = 0
        var inCode = false
        var codeLen = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length && s[i + 1] == '|') {
                cur.append('|')
                i += 2
                continue
            }
            if (c == '`') {
                var run = 0
                while (i + run < s.length && s[i + run] == '`') run++
                if (!inCode) {
                    inCode = true
                    codeLen = run
                } else if (run == codeLen) {
                    inCode = false
                }
                cur.append(s, i, i + run)
                i += run
                continue
            }
            if (c == '|' && !inCode) {
                cells.add(cur.toString())
                cur.clear()
                i++
                continue
            }
            cur.append(c)
            i++
        }
        cells.add(cur.toString())
        return cells
    }

    // ---- Lists (Nested, Ordered Start, Task Lists, Continuation) ----

    private data class ListMarker(
        val indent: Int,
        val ordered: Boolean,
        val startNumber: Int,
        val content: String,
        val contentIndent: Int,
    )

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

    private fun stripIndent(line: String, columns: Int): String {
        var removed = 0
        var idx = 0
        while (idx < line.length && removed < columns) {
            when (line[idx]) {
                ' ' -> { removed++; idx++ }
                '\t' -> { removed += 2; idx++ }
                else -> break
            }
        }
        return line.substring(idx)
    }

    private fun parseListMarker(line: String): ListMarker? {
        val indent = indentWidth(line)
        val trimmed = line.trimStart(' ', '\t')
        if (trimmed.length < 2) return null
        val bullet = BULLET_PREFIX.find(trimmed)
        if (bullet != null) {
            val content = trimmed.substring(bullet.range.last + 1)
            return ListMarker(indent, ordered = false, startNumber = 1, content = content, contentIndent = indent + bullet.value.length)
        }
        val ordered = ORDERED_PREFIX.find(trimmed)
        if (ordered != null) {
            val num = ordered.groupValues[1].toIntOrNull() ?: 1
            val content = trimmed.substring(ordered.range.last + 1)
            return ListMarker(indent, ordered = true, startNumber = num, content = content, contentIndent = indent + ordered.value.length)
        }
        return null
    }

    private fun parseList(
        lines: List<String>,
        start: Int,
        baseIndent: Int,
        ordered: Boolean,
        depth: Int,
        streaming: Boolean,
        footnotes: MutableList<FootnoteDef>?,
    ): Pair<MdBlock, Int> {
        val items = mutableListOf<MdListItem>()
        var i = start
        val firstMarker = parseListMarker(lines[i])
        val startNumber = firstMarker?.startNumber ?: 1
        while (i < lines.size) {
            val marker = parseListMarker(lines[i]) ?: break
            if (marker.indent != baseIndent || marker.ordered != ordered) break
            var itemContent = marker.content
            var checked: Boolean? = null
            val task = TASK_PREFIX.matchEntire(itemContent)
            if (task != null) {
                checked = task.groupValues[1].equals("x", ignoreCase = true)
                itemContent = task.groupValues[2]
            }
            val itemLines = mutableListOf<String>()
            itemLines.add(itemContent)
            i++
            val minContIndent = (baseIndent + 2).coerceAtLeast(marker.contentIndent)
            var inFence = parseFenceOpen(itemContent) != null
            var fenceChar = parseFenceOpen(itemContent)?.char ?: '`'
            var fenceLen = parseFenceOpen(itemContent)?.length ?: 3
            while (i < lines.size) {
                val next = lines[i]
                if (inFence) {
                    val stripped = stripIndent(next, baseIndent + 2)
                    itemLines.add(stripped)
                    if (isFenceClose(stripped, fenceChar, fenceLen)) inFence = false
                    i++
                    continue
                }
                if (next.isBlank()) {
                    // Look ahead to see if continuation/nested list follows
                    var look = i + 1
                    while (look < lines.size && lines[look].isBlank()) look++
                    if (look < lines.size && indentWidth(lines[look]) >= minContIndent) {
                        itemLines.add("")
                        i++
                        continue
                    }
                    break
                }
                val nextIndent = indentWidth(next)
                val nextMarker = parseListMarker(next)
                if (nextMarker != null && nextMarker.indent == baseIndent) {
                    break
                }
                if (nextIndent > baseIndent) {
                    val stripped = stripIndent(next, minOf(nextIndent, marker.contentIndent))
                    // Preserve relative nesting indent for nested lists
                    val preserve = if (nextMarker != null && nextMarker.indent > baseIndent) {
                        stripIndent(next, minOf(baseIndent + 2, marker.contentIndent))
                    } else {
                        stripped
                    }
                    val openF = parseFenceOpen(preserve)
                    if (openF != null) {
                        inFence = true
                        fenceChar = openF.char
                        fenceLen = openF.length
                    }
                    itemLines.add(preserve)
                    i++
                    continue
                }
                // Check for block starters at column 0 that terminate the list
                if (parseFenceOpen(next) != null ||
                    startsMathBlock(next) ||
                    headingLevel(next) > 0 ||
                    isHorizontalRule(next) ||
                    isBlockQuote(next) ||
                    FOOTNOTE_DEF.matches(next) ||
                    DETAILS_OPEN.containsMatchIn(next) ||
                    (i + 1 < lines.size && next.contains('|') && isTableDelimiter(lines[i + 1]))
                ) {
                    break
                }
                // Loose lazy continuation line? Only allow if previous wasn't blank
                if (itemLines.last().isNotBlank() && nextMarker == null) {
                    itemLines.add(next.trimStart())
                    i++
                } else {
                    break
                }
            }
            val itemBlocks = parseBlocks(itemLines, depth + 1, streaming, footnotes)
            items.add(MdListItem(itemBlocks, checked))
        }
        val block = if (ordered) MdBlock.OrderedList(items, startNumber) else MdBlock.BulletList(items)
        return block to i
    }

    // ---- Inline Parser (precedence-correct, O(N)-safe) ----

    internal fun parseInlines(text: String, streaming: Boolean = false, depth: Int = 0): List<MdInline> {
        if (text.isEmpty()) return emptyList()
        if (depth > MAX_INLINE_DEPTH) return listOf(MdInline.Text(text))
        val out = mutableListOf<MdInline>()
        val plain = StringBuilder()
        var i = 0
        fun flush() {
            if (plain.isNotEmpty()) {
                out.add(MdInline.Text(plain.toString()))
                plain.clear()
            }
        }
        while (i < text.length) {
            val c = text[i]
            // 1. Hard newline
            if (c == '\n') {
                flush()
                out.add(MdInline.LineBreak)
                i++
                continue
            }
            // 2. Backslash escape
            if (c == '\\' && i + 1 < text.length) {
                val next = text[i + 1]
                if (next == '(') {
                    val close = text.indexOf("\\)", i + 2)
                    if (close > i + 2) {
                        flush()
                        out.add(MdInline.Math(text.substring(i + 2, close).trim()))
                        i = close + 2
                        continue
                    } else if (streaming) {
                        flush()
                        out.add(MdInline.Math(text.substring(i + 2).trim()))
                        i = text.length
                        continue
                    }
                }
                if (next in ESCAPABLE_CHARS) {
                    plain.append(next)
                    i += 2
                    continue
                }
            }
            // 3. Inline code span (multi-backtick safe; runs BEFORE emphasis!)
            if (c == '`') {
                var run = 0
                while (i + run < text.length && text[i + run] == '`') run++
                val close = findMatchingBackticks(text, i + run, run)
                if (close >= 0) {
                    flush()
                    var content = text.substring(i + run, close)
                    if (content.length >= 2 && content.startsWith(' ') && content.endsWith(' ') && content.any { it != ' ' }) {
                        content = content.substring(1, content.length - 1)
                    }
                    out.add(MdInline.Code(content))
                    i = close + run
                    continue
                } else if (streaming && i + run < text.length) {
                    flush()
                    out.add(MdInline.Code(text.substring(i + run)))
                    i = text.length
                    continue
                } else {
                    plain.append(text, i, i + run)
                    i += run
                    continue
                }
            }
            // 4. Inline math $...$ (currency-safe!)
            if (c == '$' && (i == 0 || text[i - 1] != '\\') && (i + 1 < text.length && !text[i + 1].isWhitespace() && text[i + 1] != '$')) {
                val close = findInlineMathClose(text, i + 1)
                if (close > i + 1) {
                    val expr = text.substring(i + 1, close)
                    // Avoid mistaking "$5 ... $10" for math when purely numeric? Handled by after-close digit check.
                    flush()
                    out.add(MdInline.Math(expr.trim()))
                    i = close + 1
                    continue
                }
            }
            // 5. HTML entities &...;
            if (c == '&') {
                val entity = tryDecodeEntity(text, i)
                if (entity != null) {
                    plain.append(entity.first)
                    i = entity.second
                    continue
                }
            }
            // 6. Safe inline HTML tags & <https://...> angle autolinks
            if (c == '<') {
                val html = tryParseInlineHtml(text, i, streaming, depth)
                if (html != null) {
                    flush()
                    out.add(html.first)
                    i = html.second
                    continue
                }
                val autoLink = tryParseAngleAutolink(text, i)
                if (autoLink != null) {
                    flush()
                    out.add(autoLink.first)
                    i = autoLink.second
                    continue
                }
            }
            // 7. Image ![alt](url)
            if (c == '!' && i + 1 < text.length && text[i + 1] == '[') {
                val img = tryParseLinkOrImage(text, i + 1, isImage = true, streaming = streaming, depth = depth)
                if (img != null) {
                    flush()
                    out.add(img.first)
                    i = img.second
                    continue
                }
            }
            // 8. Footnote ref [^id] or Link [label](url)
            if (c == '[') {
                if (i + 1 < text.length && text[i + 1] == '^') {
                    val close = text.indexOf(']', i + 2)
                    if (close > i + 2 && close - i <= 24) {
                        val id = text.substring(i + 2, close)
                        if (id.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
                            flush()
                            out.add(MdInline.FootnoteRef(id))
                            i = close + 1
                            continue
                        }
                    }
                }
                val link = tryParseLinkOrImage(text, i, isImage = false, streaming = streaming, depth = depth)
                if (link != null) {
                    flush()
                    out.add(link.first)
                    i = link.second
                    continue
                }
            }
            // 9. Bare autolinks http:// or https://
            if (c == 'h' && (text.startsWith("https://", i) || text.startsWith("http://", i)) &&
                (i == 0 || !text[i - 1].isLetterOrDigit())
            ) {
                val bare = tryParseBareUrl(text, i)
                if (bare != null) {
                    flush()
                    out.add(bare.first)
                    i = bare.second
                    continue
                }
            }
            // 10. Emphasis & decorations (***, **, __, ~~, ==, *, _)
            if (text.startsWith("***", i)) {
                val end = findClosingDelimiter(text, i + 3, "***")
                if (end > i + 3) {
                    flush()
                    out.add(MdInline.BoldItalic(parseInlines(text.substring(i + 3, end), streaming, depth + 1)))
                    i = end + 3
                    continue
                } else if (streaming && i + 3 < text.length) {
                    flush()
                    out.add(MdInline.BoldItalic(parseInlines(text.substring(i + 3), streaming, depth + 1)))
                    i = text.length
                    continue
                }
            }
            if (text.startsWith("**", i)) {
                val end = findClosingDelimiter(text, i + 2, "**")
                if (end > i + 2) {
                    flush()
                    out.add(MdInline.Bold(parseInlines(text.substring(i + 2, end), streaming, depth + 1)))
                    i = end + 2
                    continue
                } else if (streaming && i + 2 < text.length && !text[i + 2].isWhitespace()) {
                    flush()
                    out.add(MdInline.Bold(parseInlines(text.substring(i + 2), streaming, depth + 1)))
                    i = text.length
                    continue
                }
            }
            if (text.startsWith("__", i) && isLeftWordBoundary(text, i)) {
                val end = findClosingDelimiterWordBoundary(text, i + 2, "__")
                if (end > i + 2) {
                    flush()
                    out.add(MdInline.Bold(parseInlines(text.substring(i + 2, end), streaming, depth + 1)))
                    i = end + 2
                    continue
                }
            }
            if (text.startsWith("~~", i)) {
                val end = findClosingDelimiter(text, i + 2, "~~")
                if (end > i + 2) {
                    flush()
                    out.add(MdInline.Strikethrough(parseInlines(text.substring(i + 2, end), streaming, depth + 1)))
                    i = end + 2
                    continue
                } else if (streaming && i + 2 < text.length && !text[i + 2].isWhitespace()) {
                    flush()
                    out.add(MdInline.Strikethrough(parseInlines(text.substring(i + 2), streaming, depth + 1)))
                    i = text.length
                    continue
                }
            }
            if (text.startsWith("==", i)) {
                val end = findClosingDelimiter(text, i + 2, "==")
                if (end > i + 2) {
                    flush()
                    out.add(MdInline.Highlight(parseInlines(text.substring(i + 2, end), streaming, depth + 1)))
                    i = end + 2
                    continue
                }
            }
            if (c == '*' && (i + 1 < text.length && !text[i + 1].isWhitespace() && text[i + 1] != '*')) {
                val end = findSingleEmphasisClose(text, i + 1, '*', wordBoundary = false)
                if (end > i + 1) {
                    flush()
                    out.add(MdInline.Italic(parseInlines(text.substring(i + 1, end), streaming, depth + 1)))
                    i = end + 1
                    continue
                }
            }
            if (c == '_' && isLeftWordBoundary(text, i) &&
                (i + 1 < text.length && !text[i + 1].isWhitespace() && text[i + 1] != '_')
            ) {
                val end = findSingleEmphasisClose(text, i + 1, '_', wordBoundary = true)
                if (end > i + 1) {
                    flush()
                    out.add(MdInline.Italic(parseInlines(text.substring(i + 1, end), streaming, depth + 1)))
                    i = end + 1
                    continue
                }
            }

            plain.append(c)
            i++
        }
        flush()
        return out
    }

    private fun isLeftWordBoundary(text: String, pos: Int): Boolean {
        if (pos == 0) return true
        return !text[pos - 1].isLetterOrDigit()
    }

    private fun isRightWordBoundary(text: String, endExclusive: Int): Boolean {
        if (endExclusive >= text.length) return true
        return !text[endExclusive].isLetterOrDigit()
    }

    private fun findMatchingBackticks(text: String, start: Int, runLen: Int): Int {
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

    private fun findClosingDelimiter(text: String, start: Int, delim: String): Int {
        var i = start
        while (i <= text.length - delim.length) {
            if (text[i] == '\\') { i += 2; continue }
            if (text[i] == '`') {
                var r = 0
                while (i + r < text.length && text[i + r] == '`') r++
                val close = findMatchingBackticks(text, i + r, r)
                i = if (close >= 0) close + r else i + r
                continue
            }
            if (text.startsWith(delim, i) && i > start && !text[i - 1].isWhitespace()) {
                return i
            }
            i++
        }
        return -1
    }

    private fun findClosingDelimiterWordBoundary(text: String, start: Int, delim: String): Int {
        var i = start
        while (i <= text.length - delim.length) {
            if (text[i] == '\\') { i += 2; continue }
            if (text[i] == '`') {
                var r = 0
                while (i + r < text.length && text[i + r] == '`') r++
                val close = findMatchingBackticks(text, i + r, r)
                i = if (close >= 0) close + r else i + r
                continue
            }
            if (text.startsWith(delim, i) && i > start && !text[i - 1].isWhitespace() &&
                isRightWordBoundary(text, i + delim.length)
            ) {
                return i
            }
            i++
        }
        return -1
    }

    private fun findSingleEmphasisClose(text: String, start: Int, ch: Char, wordBoundary: Boolean): Int {
        var i = start
        while (i < text.length) {
            val cur = text[i]
            if (cur == '\\') { i += 2; continue }
            if (cur == '`') {
                var r = 0
                while (i + r < text.length && text[i + r] == '`') r++
                val close = findMatchingBackticks(text, i + r, r)
                i = if (close >= 0) close + r else i + r
                continue
            }
            if (cur == ch) {
                val isDouble = (i + 1 < text.length && text[i + 1] == ch)
                if (isDouble) { i += 2; continue }
                val prevOk = i > start && !text[i - 1].isWhitespace()
                val nextOk = !wordBoundary || isRightWordBoundary(text, i + 1)
                if (prevOk && nextOk) return i
            }
            i++
        }
        return -1
    }

    private fun findInlineMathClose(text: String, start: Int): Int {
        var i = start
        while (i < text.length) {
            val c = text[i]
            if (c == '\\') { i += 2; continue }
            if (c == '\n') return -1
            if (c == '$' && i > start) {
                // Preceded by whitespace means a new opening '$' (e.g. "Pay $5 where $x = 1$").
                if (text[i - 1].isWhitespace()) return -1
                // Reject if followed by a digit (currency pattern like "$5 and $10").
                val afterDigit = i + 1 < text.length && text[i + 1].isDigit()
                if (!afterDigit) return i
            }
            i++
        }
        return -1
    }

    private fun tryParseLinkOrImage(
        text: String,
        bracketStart: Int,
        isImage: Boolean,
        streaming: Boolean,
        depth: Int,
    ): Pair<MdInline, Int>? {
        // Scan matching ']' allowing nested brackets and backticks
        var j = bracketStart + 1
        var bracketDepth = 1
        while (j < text.length && bracketDepth > 0) {
            when (text[j]) {
                '\\' -> j += 2
                '`' -> {
                    var r = 0
                    while (j + r < text.length && text[j + r] == '`') r++
                    val close = findMatchingBackticks(text, j + r, r)
                    j = if (close >= 0) close + r else j + r
                }
                '[' -> { bracketDepth++; j++ }
                ']' -> { bracketDepth--; j++ }
                else -> j++
            }
        }
        if (bracketDepth != 0) return null
        val closeBracket = j - 1
        if (closeBracket + 1 >= text.length || text[closeBracket + 1] != '(') return null
        val label = text.substring(bracketStart + 1, closeBracket)
        val urlStart = closeBracket + 2
        // Balanced parenthesis scan inside URL
        var k = urlStart
        var parenDepth = 0
        while (k < text.length) {
            val ch = text[k]
            when {
                ch == '\\' && k + 1 < text.length -> k += 2
                ch == '(' -> { parenDepth++; k++ }
                ch == ')' -> {
                    if (parenDepth == 0) break
                    parenDepth--
                    k++
                }
                else -> k++
            }
        }
        if (k >= text.length || text[k] != ')') {
            if (streaming && !isImage) {
                val labelInlines = parseInlines(label, streaming = true, depth = depth + 1)
                return MdInline.Text(inlinesPlain(labelInlines)) to text.length
            }
            return null
        }
        var rawUrl = text.substring(urlStart, k).trim()
        // Strip optional markdown title: (https://example.com "Title")
        val spaceIdx = rawUrl.indexOfFirst { it.isWhitespace() }
        if (spaceIdx > 0) {
            val after = rawUrl.substring(spaceIdx).trim()
            if (after.startsWith('"') || after.startsWith('\'')) {
                rawUrl = rawUrl.substring(0, spaceIdx)
            }
        }
        if (rawUrl.startsWith('<') && rawUrl.endsWith('>')) {
            rawUrl = rawUrl.substring(1, rawUrl.length - 1).trim()
        }
        val inline = if (isImage) {
            MdInline.Image(alt = label, url = rawUrl)
        } else {
            val labelInlines = parseInlines(label, streaming, depth + 1)
            MdInline.Link(text = inlinesPlain(labelInlines), url = rawUrl, labelInlines = labelInlines)
        }
        return inline to (k + 1)
    }

    private fun tryParseAngleAutolink(text: String, start: Int): Pair<MdInline, Int>? {
        val close = text.indexOf('>', start + 1)
        if (close <= start + 1) return null
        val inner = text.substring(start + 1, close)
        if (inner.contains(' ') || inner.contains('\n')) return null
        if (sanitizeUrl(inner) != null) {
            return MdInline.Link(inner, inner, listOf(MdInline.Text(inner))) to (close + 1)
        }
        return null
    }

    private fun tryParseBareUrl(text: String, start: Int): Pair<MdInline, Int>? {
        var end = start
        while (end < text.length && !text[end].isWhitespace() && text[end] != '<' && text[end] != '>') end++
        // Trim trailing punctuation not balanced inside URL
        while (end > start) {
            val last = text[end - 1]
            if (last in ".,;:!?") {
                end--
            } else if (last == ')') {
                val sub = text.substring(start, end)
                if (sub.count { it == ')' } > sub.count { it == '(' }) end-- else break
            } else if (last == ']') {
                val sub = text.substring(start, end)
                if (sub.count { it == ']' } > sub.count { it == '[' }) end-- else break
            } else {
                break
            }
        }
        val url = text.substring(start, end)
        if (url.length <= 10 || sanitizeUrl(url) == null) return null
        return MdInline.Link(url, url, listOf(MdInline.Text(url))) to end
    }

    private fun tryParseInlineHtml(text: String, start: Int, streaming: Boolean, depth: Int): Pair<MdInline, Int>? {
        val brMatch = BR_TAG.matchAt(text, start)
        if (brMatch != null) return MdInline.LineBreak to (brMatch.range.last + 1)
        val pairMatch = INLINE_HTML_TAG.matchAt(text, start) ?: return null
        val tag = pairMatch.groupValues[1].lowercase(Locale.ROOT)
        val inner = pairMatch.groupValues[2]
        val end = pairMatch.range.last + 1
        val node = when (tag) {
            "kbd" -> MdInline.Kbd(inner.trim())
            "sup" -> MdInline.Superscript(inner)
            "sub" -> MdInline.Subscript(inner)
            "u" -> MdInline.Underline(parseInlines(inner, streaming, depth + 1))
            "mark" -> MdInline.Highlight(parseInlines(inner, streaming, depth + 1))
            "del", "s", "strike" -> MdInline.Strikethrough(parseInlines(inner, streaming, depth + 1))
            "b", "strong" -> MdInline.Bold(parseInlines(inner, streaming, depth + 1))
            "i", "em" -> MdInline.Italic(parseInlines(inner, streaming, depth + 1))
            "code" -> MdInline.Code(inner)
            else -> return null
        }
        return node to end
    }

    private fun tryDecodeEntity(text: String, start: Int): Pair<String, Int>? {
        val semi = text.indexOf(';', start + 1)
        if (semi <= start + 1 || semi - start > 12) return null
        val name = text.substring(start + 1, semi)
        val decoded = when {
            name == "amp" -> "&"
            name == "lt" -> "<"
            name == "gt" -> ">"
            name == "quot" -> "\""
            name == "apos" -> "'"
            name == "nbsp" -> "\u00A0"
            name == "mdash" -> "—"
            name == "ndash" -> "–"
            name == "hellip" -> "…"
            name == "times" -> "×"
            name == "minus" -> "−"
            name == "plusmn" -> "±"
            name == "copy" -> "©"
            name == "reg" -> "®"
            name == "deg" -> "°"
            name.startsWith("#x") || name.startsWith("#X") -> {
                val cp = name.substring(2).toIntOrNull(16) ?: return null
                if (cp in 0x20..0xD7FF || cp in 0xE000..0x10FFFF) String(Character.toChars(cp)) else return null
            }
            name.startsWith('#') -> {
                val cp = name.substring(1).toIntOrNull(10) ?: return null
                if (cp in 0x20..0xD7FF || cp in 0xE000..0x10FFFF) String(Character.toChars(cp)) else return null
            }
            else -> return null
        }
        return decoded to (semi + 1)
    }

    private const val ESCAPABLE_CHARS = "\\`*_{}[]()#+-.!~|$<>"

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
    private val BR_TAG = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val INLINE_HTML_TAG = Regex(
        """<(kbd|sup|sub|u|mark|del|s|strike|b|strong|i|em|code)>(.*?)</\1>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
}
