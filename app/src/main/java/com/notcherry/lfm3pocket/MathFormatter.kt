@file:Suppress(
    "CyclomaticComplexMethod",
    "ComplexCondition",
    "LoopWithTooManyJumpStatements",
    "MaxLineLength",
    "ReturnCount",
    "TooManyFunctions",
) // Pure-Kotlin LaTeX math AST parser & formatter.

package com.notcherry.lfm3pocket

/**
 * Pure-Kotlin offline LaTeX math AST parser and Unicode/inline formatter.
 * Bounded recursion depth; never throws on malformed input.
 */
sealed class MathNode {
    data class Symbol(
        val text: String,
        val italic: Boolean = false,
        val bold: Boolean = false,
    ) : MathNode()

    data class Group(
        val children: List<MathNode>,
    ) : MathNode()

    data class Frac(
        val numerator: List<MathNode>,
        val denominator: List<MathNode>,
    ) : MathNode()

    data class Sqrt(
        val radicand: List<MathNode>,
        val index: List<MathNode>? = null,
    ) : MathNode()

    data class Script(
        val base: List<MathNode>,
        val sub: List<MathNode>? = null,
        val sup: List<MathNode>? = null,
    ) : MathNode()

    data class BigOp(
        val symbol: String,
        val lower: List<MathNode>? = null,
        val upper: List<MathNode>? = null,
    ) : MathNode()

    data class Matrix(
        val rows: List<List<List<MathNode>>>,
        val leftDelim: String,
        val rightDelim: String,
    ) : MathNode()
}

enum class MathScriptKind { NORMAL, SUPER, SUB }

data class MathInlineRun(
    val text: String,
    val script: MathScriptKind = MathScriptKind.NORMAL,
    val italic: Boolean = false,
    val bold: Boolean = false,
)

object MathFormatter {
    private const val MAX_DEPTH = 10

    fun parseTree(latex: String): List<MathNode> {
        if (latex.isBlank()) return emptyList()
        return try {
            MathParser(latex.trim(), MAX_DEPTH).parseSeq(0, stopAt = null)
        } catch (_: Exception) {
            listOf(MathNode.Symbol(latex.trim()))
        }
    }

    fun formatInlineRuns(latex: String): List<MathInlineRun> {
        val out = mutableListOf<MathInlineRun>()
        flattenInline(parseTree(latex), out, MathScriptKind.NORMAL)
        return mergeAdjacentRuns(out)
    }

    fun toPlainUnicode(latex: String): String =
        buildString {
            appendPlain(parseTree(latex), this)
        }.trim()

    private fun flattenInline(
        nodes: List<MathNode>,
        out: MutableList<MathInlineRun>,
        script: MathScriptKind,
    ) {
        for (node in nodes) {
            when (node) {
                is MathNode.Symbol -> out.add(MathInlineRun(node.text, script, node.italic, node.bold))
                is MathNode.Group -> flattenInline(node.children, out, script)
                is MathNode.Frac -> flattenFrac(node, out, script)
                is MathNode.Sqrt -> flattenSqrt(node, out, script)
                is MathNode.Script -> flattenScript(node, out, script)
                is MathNode.BigOp -> flattenBigOp(node, out, script)
                is MathNode.Matrix -> flattenMatrix(node, out, script)
            }
        }
    }

    private fun flattenFrac(
        node: MathNode.Frac,
        out: MutableList<MathInlineRun>,
        script: MathScriptKind,
    ) {
        val numSimple = isSimpleInline(node.numerator)
        val denSimple = isSimpleInline(node.denominator)
        if (!numSimple) out.add(MathInlineRun("(", script))
        flattenInline(node.numerator, out, script)
        if (!numSimple) out.add(MathInlineRun(")", script))
        out.add(MathInlineRun("/", script))
        if (!denSimple) out.add(MathInlineRun("(", script))
        flattenInline(node.denominator, out, script)
        if (!denSimple) out.add(MathInlineRun(")", script))
    }

    private fun flattenSqrt(
        node: MathNode.Sqrt,
        out: MutableList<MathInlineRun>,
        script: MathScriptKind,
    ) {
        node.index?.let { flattenInline(it, out, MathScriptKind.SUPER) }
        out.add(MathInlineRun("√(", script))
        flattenInline(node.radicand, out, script)
        out.add(MathInlineRun(")", script))
    }

    private fun flattenScript(
        node: MathNode.Script,
        out: MutableList<MathInlineRun>,
        script: MathScriptKind,
    ) {
        flattenInline(node.base, out, script)
        node.sub?.let { flattenInline(it, out, MathScriptKind.SUB) }
        node.sup?.let { flattenInline(it, out, MathScriptKind.SUPER) }
    }

    private fun flattenBigOp(
        node: MathNode.BigOp,
        out: MutableList<MathInlineRun>,
        script: MathScriptKind,
    ) {
        out.add(MathInlineRun(node.symbol, script))
        node.lower?.let { flattenInline(it, out, MathScriptKind.SUB) }
        node.upper?.let { flattenInline(it, out, MathScriptKind.SUPER) }
    }

    private fun flattenMatrix(
        node: MathNode.Matrix,
        out: MutableList<MathInlineRun>,
        script: MathScriptKind,
    ) {
        out.add(MathInlineRun(node.leftDelim, script))
        node.rows.forEachIndexed { r, row ->
            if (r > 0) out.add(MathInlineRun("; ", script))
            row.forEachIndexed { c, cell ->
                if (c > 0) out.add(MathInlineRun(", ", script))
                flattenInline(cell, out, script)
            }
        }
        out.add(MathInlineRun(node.rightDelim, script))
    }

    private fun isSimpleInline(nodes: List<MathNode>): Boolean {
        val text = buildString { appendPlain(nodes, this) }.trim()
        return text.length <= 2 && text.all { it.isLetterOrDigit() || it in "αβγδεζηθικλμνξοπρστυφχψωπ" }
    }

    private fun mergeAdjacentRuns(runs: List<MathInlineRun>): List<MathInlineRun> {
        if (runs.size <= 1) return runs
        val out = ArrayList<MathInlineRun>(runs.size)
        for (run in runs) {
            if (run.text.isEmpty()) continue
            val prev = out.lastOrNull()
            if (prev != null && prev.script == run.script && prev.italic == run.italic && prev.bold == run.bold) {
                out[out.lastIndex] = prev.copy(text = prev.text + run.text)
            } else {
                out.add(run)
            }
        }
        return out
    }

    internal fun appendPlain(
        nodes: List<MathNode>,
        sb: StringBuilder,
    ) {
        for (node in nodes) {
            when (node) {
                is MathNode.Symbol -> sb.append(node.text)
                is MathNode.Group -> appendPlain(node.children, sb)
                is MathNode.Frac -> {
                    sb.append('(')
                    appendPlain(node.numerator, sb)
                    sb.append(")/(")
                    appendPlain(node.denominator, sb)
                    sb.append(')')
                }
                is MathNode.Sqrt -> {
                    node.index?.let { appendPlain(it, sb) }
                    sb.append("√(")
                    appendPlain(node.radicand, sb)
                    sb.append(')')
                }
                is MathNode.Script -> appendScriptPlain(node, sb)
                is MathNode.BigOp -> {
                    sb.append(node.symbol)
                    node.lower?.let {
                        sb.append('_')
                        appendPlain(it, sb)
                    }
                    node.upper?.let {
                        sb.append('^')
                        appendPlain(it, sb)
                    }
                }
                is MathNode.Matrix -> appendMatrixPlain(node, sb)
            }
        }
    }

    private fun appendScriptPlain(
        node: MathNode.Script,
        sb: StringBuilder,
    ) {
        appendPlain(node.base, sb)
        node.sub?.let {
            val sub = buildString { appendPlain(it, this) }
            sb.append('_').append(if (sub.length > 1) "{$sub}" else sub)
        }
        node.sup?.let {
            val sup = buildString { appendPlain(it, this) }
            sb.append('^').append(if (sup.length > 1) "{$sup}" else sup)
        }
    }

    private fun appendMatrixPlain(
        node: MathNode.Matrix,
        sb: StringBuilder,
    ) {
        sb.append(node.leftDelim)
        node.rows.forEachIndexed { r, row ->
            if (r > 0) sb.append("; ")
            row.forEachIndexed { c, cell ->
                if (c > 0) sb.append(", ")
                appendPlain(cell, sb)
            }
        }
        sb.append(node.rightDelim)
    }
}

private class MathParser(
    private val src: String,
    private val maxDepth: Int,
) {
    private var pos = 0

    fun parseSeq(
        depth: Int,
        stopAt: Char?,
    ): List<MathNode> {
        if (depth > maxDepth) return emptyList()
        val out = mutableListOf<MathNode>()
        while (pos < src.length) {
            val c = src[pos]
            if (stopAt != null && c == stopAt) {
                pos++
                break
            }
            if (c == '}' && stopAt == null) {
                pos++
                continue
            }
            when {
                c.isWhitespace() -> consumeSpace(out)
                c == '_' || c == '^' -> consumeScript(out, depth)
                else -> out.addAll(parseAtom(depth))
            }
        }
        return out
    }

    private fun consumeSpace(out: MutableList<MathNode>) {
        pos++
        val last = out.lastOrNull()
        if (last != null && (last !is MathNode.Symbol || !last.text.endsWith(' '))) {
            out.add(MathNode.Symbol(" "))
        }
    }

    private fun consumeScript(
        out: MutableList<MathNode>,
        depth: Int,
    ) {
        // Drop whitespace preceding '_' or '^' so "\sum _{i=1}^n" and "x ^ 2" attach to the real base.
        while (out.isNotEmpty() && (out.last() as? MathNode.Symbol)?.text?.isBlank() == true) {
            out.removeAt(out.lastIndex)
        }
        val base = if (out.isNotEmpty()) listOf(out.removeAt(out.lastIndex)) else listOf(MathNode.Symbol(""))
        var sub: List<MathNode>? = null
        var sup: List<MathNode>? = null
        while (pos < src.length && (src[pos] == '_' || src[pos] == '^')) {
            val kind = src[pos++]
            skipWs()
            val arg = parseAtom(depth + 1)
            if (kind == '_') sub = arg else sup = arg
            val saved = pos
            skipWs()
            if (pos >= src.length || (src[pos] != '_' && src[pos] != '^')) {
                pos = saved
                break
            }
        }
        val firstBase = base.singleOrNull()
        out.add(
            if (firstBase is MathNode.BigOp) {
                firstBase.copy(lower = sub ?: firstBase.lower, upper = sup ?: firstBase.upper)
            } else {
                MathNode.Script(base, sub = sub, sup = sup)
            },
        )
    }

    private fun parseAtom(depth: Int): List<MathNode> {
        if (depth > maxDepth || pos >= src.length) return emptyList()
        val c = src[pos]
        return when {
            c == '{' -> {
                pos++
                listOf(MathNode.Group(parseSeq(depth + 1, stopAt = '}')))
            }
            c == '\\' -> parseCommand(depth)
            c.isLetter() -> {
                pos++
                listOf(MathNode.Symbol(c.toString(), italic = true))
            }
            c == '-' -> {
                pos++
                listOf(MathNode.Symbol("−"))
            }
            else -> {
                pos++
                listOf(MathNode.Symbol(c.toString()))
            }
        }
    }

    private fun parseCommand(depth: Int): List<MathNode> {
        if (depth > maxDepth) return emptyList()
        pos++
        if (pos >= src.length) return listOf(MathNode.Symbol("\\"))
        if (!src[pos].isLetter()) {
            val ch = src[pos++].toString()
            return listOf(MathNode.Symbol(MathSymbols.SYMBOLS[ch] ?: ch))
        }
        val start = pos
        while (pos < src.length && src[pos].isLetter()) pos++
        return dispatchCommand(src.substring(start, pos), depth)
    }

    private fun dispatchCommand(
        cmd: String,
        depth: Int,
    ): List<MathNode> =
        when (cmd) {
            "left", "right", "bigl", "bigr", "Bigl", "Bigr", "limits", "nolimits" -> skipDelimiterCmd(cmd)
            "frac", "dfrac", "tfrac", "cfrac" -> {
                skipWs()
                val num = parseGroupOrAtom(depth + 1)
                skipWs()
                val den = parseGroupOrAtom(depth + 1)
                listOf(MathNode.Frac(num, den))
            }
            "sqrt" -> parseSqrt(depth + 1)
            "text", "textrm", "mathrm", "operatorname", "mbox" -> {
                skipWs()
                listOf(MathNode.Symbol(readBraceText()))
            }
            "mathbf", "textbf", "bm", "boldsymbol" -> {
                skipWs()
                listOf(MathNode.Symbol(readBraceText(), bold = true))
            }
            "mathit", "textit", "mathcal" -> {
                skipWs()
                listOf(MathNode.Symbol(readBraceText(), italic = true))
            }
            "mathbb" -> {
                skipWs()
                listOf(
                    MathNode.Symbol(readBraceText().map { MathSymbols.BLACKBOARD_BOLD[it.toString()] ?: it.toString() }.joinToString("")),
                )
            }
            "begin" -> parseEnvironment(depth + 1)
            "end" -> {
                skipWs()
                readBraceText()
                emptyList()
            }
            in MathSymbols.COMBINING_ACCENTS -> parseAccent(cmd, depth + 1)
            in MathSymbols.BIG_OPS -> listOf(MathNode.BigOp(MathSymbols.BIG_OPS[cmd] ?: cmd))
            in MathSymbols.UPRIGHT_FUNCS -> listOf(MathNode.Symbol(cmd))
            in MathSymbols.SYMBOLS -> listOf(MathNode.Symbol(MathSymbols.SYMBOLS[cmd] ?: cmd))
            else -> listOf(MathNode.Symbol(cmd))
        }

    private fun skipDelimiterCmd(cmd: String): List<MathNode> {
        skipWs()
        if (pos < src.length && src[pos] == '.' && (cmd == "left" || cmd == "right")) pos++
        return emptyList()
    }

    private fun parseSqrt(depth: Int): List<MathNode> {
        skipWs()
        val index =
            if (pos < src.length && src[pos] == '[') {
                pos++
                parseSeq(depth, stopAt = ']')
            } else {
                null
            }
        skipWs()
        return listOf(MathNode.Sqrt(parseGroupOrAtom(depth), index))
    }

    private fun parseAccent(
        cmd: String,
        depth: Int,
    ): List<MathNode> {
        skipWs()
        val text = buildString { MathFormatter.appendPlain(parseGroupOrAtom(depth), this) }.trim()
        val accent = MathSymbols.COMBINING_ACCENTS[cmd] ?: '\u0302'
        return listOf(MathNode.Symbol("$text$accent", italic = text.length == 1 && text[0].isLetter()))
    }

    private fun parseEnvironment(depth: Int): List<MathNode> {
        skipWs()
        val env = readBraceText().trim()
        val endTag = "\\end{$env}"
        val endIdx = src.indexOf(endTag, pos)
        val body =
            if (endIdx >=
                0
            ) {
                src.substring(pos, endIdx).also { pos = endIdx + endTag.length }
            } else {
                src.substring(pos).also { pos = src.length }
            }
        val (left, right) = envDelimiters(env)
        val rows =
            body.split("\\\\").mapNotNull { row ->
                row
                    .trim()
                    .takeIf { it.isNotEmpty() }
                    ?.split('&')
                    ?.map { MathParser(it.trim(), maxDepth).parseSeq(depth, null) }
            }
        return if (rows.isEmpty()) emptyList() else listOf(MathNode.Matrix(rows, left, right))
    }

    private fun envDelimiters(env: String): Pair<String, String> =
        when (env) {
            "pmatrix" -> "(" to ")"
            "bmatrix" -> "[" to "]"
            "Bmatrix" -> "{" to "}"
            "vmatrix" -> "|" to "|"
            "Vmatrix" -> "‖" to "‖"
            "cases" -> "{" to ""
            else -> "" to ""
        }

    private fun parseGroupOrAtom(depth: Int): List<MathNode> {
        skipWs()
        if (pos >= src.length) return emptyList()
        return if (src[pos] == '{') {
            pos++
            parseSeq(depth, stopAt = '}')
        } else {
            parseAtom(depth)
        }
    }

    private fun readBraceText(): String {
        skipWs()
        if (pos >= src.length) return ""
        if (src[pos] != '{') return src[pos++].toString()
        pos++
        var depth = 1
        val start = pos
        while (pos < src.length && depth > 0) {
            when (src[pos]) {
                '\\' -> pos += 2
                '{' -> {
                    depth++
                    pos++
                }
                '}' -> {
                    depth--
                    pos++
                }
                else -> pos++
            }
        }
        val end = if (depth == 0) pos - 1 else pos
        return src.substring(start, end.coerceAtLeast(start))
    }

    private fun skipWs() {
        while (pos < src.length && src[pos].isWhitespace()) pos++
    }
}
