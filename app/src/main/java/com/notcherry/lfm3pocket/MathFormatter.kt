package com.notcherry.lfm3pocket

/**
 * Pure-Kotlin offline LaTeX math AST parser and Unicode/inline formatter.
 * Zero Android/Compose dependencies; bounded recursion depth; never throws on malformed input.
 */
sealed class MathNode {
    data class Symbol(val text: String, val italic: Boolean = false, val bold: Boolean = false) : MathNode()
    data class Group(val children: List<MathNode>) : MathNode()
    data class Frac(val numerator: List<MathNode>, val denominator: List<MathNode>) : MathNode()
    data class Sqrt(val radicand: List<MathNode>, val index: List<MathNode>? = null) : MathNode()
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

    private val SYMBOLS: Map<String, String> = mapOf(
        // Greek lowercase
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ",
        "epsilon" to "ε", "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η",
        "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
        "omicron" to "ο", "pi" to "π", "varpi" to "ϖ", "rho" to "ρ",
        "varrho" to "ϱ", "sigma" to "σ", "varsigma" to "ς", "tau" to "τ",
        "upsilon" to "υ", "phi" to "φ", "varphi" to "ϕ", "chi" to "χ",
        "psi" to "ψ", "omega" to "ω",
        // Greek uppercase
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ",
        "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ",
        "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
        // Operators & binary relations
        "times" to "×", "div" to "÷", "cdot" to "·", "cdots" to "⋯",
        "ldots" to "…", "dots" to "…", "vdots" to "⋮", "ddots" to "⋱",
        "pm" to "±", "mp" to "∓", "ast" to "∗", "star" to "⋆", "circ" to "∘",
        "bullet" to "•", "oplus" to "⊕", "ominus" to "⊖", "otimes" to "⊗",
        "odot" to "⊙", "cap" to "∩", "cup" to "∪", "setminus" to "∖",
        // Comparisons
        "leq" to "≤", "le" to "≤", "geq" to "≥", "ge" to "≥",
        "neq" to "≠", "ne" to "≠", "approx" to "≈", "equiv" to "≡",
        "sim" to "∼", "simeq" to "≃", "cong" to "≅", "propto" to "∝",
        "ll" to "≪", "gg" to "≫", "prec" to "≺", "succ" to "≻",
        "perp" to "⊥", "parallel" to "∥", "mid" to "∣",
        // Logic & sets
        "forall" to "∀", "exists" to "∃", "nexists" to "∄", "in" to "∈",
        "notin" to "∉", "ni" to "∋", "subset" to "⊂", "subseteq" to "⊆",
        "supset" to "⊃", "supseteq" to "⊇", "emptyset" to "∅", "varnothing" to "∅",
        "neg" to "¬", "lnot" to "¬", "land" to "∧", "wedge" to "∧",
        "lor" to "∨", "vee" to "∨", "therefore" to "∴", "because" to "∵",
        // Arrows
        "to" to "→", "rightarrow" to "→", "leftarrow" to "←", "gets" to "←",
        "leftrightarrow" to "↔", "Rightarrow" to "⇒", "implies" to "⇒",
        "Leftarrow" to "⇐", "Leftrightarrow" to "⇔", "iff" to "⇔",
        "uparrow" to "↑", "downarrow" to "↓", "mapsto" to "↦",
        "nearrow" to "↗", "searrow" to "↘", "longrightarrow" to "⟶",
        "longleftarrow" to "⟵", "Longrightarrow" to "⟹", "Longleftrightarrow" to "⟺",
        // Calculus & special
        "infty" to "∞", "partial" to "∂", "nabla" to "∇", "hbar" to "ℏ",
        "ell" to "ℓ", "Re" to "ℜ", "Im" to "ℑ", "aleph" to "ℵ",
        "angle" to "∠", "triangle" to "△", "degree" to "°", "prime" to "′",
        "langle" to "⟨", "rangle" to "⟩", "lceil" to "⌈", "rceil" to "⌉",
        "lfloor" to "⌊", "rfloor" to "⌋", "Vert" to "‖", "lVert" to "‖", "rVert" to "‖",
        "vert" to "|", "lvert" to "|", "rvert" to "|",
        // Spacing
        "," to " ", ";" to " ", ":" to " ", "!" to "", "quad" to "  ", "qquad" to "    ",
        " " to " ",
        // Escaped literals
        "{" to "{", "}" to "}", "%" to "%", "$" to "$", "&" to "&", "_" to "_", "#" to "#",
        "\\" to "\n",
    )

    private val BIG_OPS: Map<String, String> = mapOf(
        "sum" to "∑",
        "prod" to "∏",
        "coprod" to "∐",
        "int" to "∫",
        "iint" to "∬",
        "iiint" to "∭",
        "oint" to "∮",
        "lim" to "lim",
        "limsup" to "lim sup",
        "liminf" to "lim inf",
        "bigcup" to "⋃",
        "bigcap" to "⋂",
        "bigoplus" to "⨁",
        "bigotimes" to "⨂",
        "sup" to "sup",
        "inf" to "inf",
        "max" to "max",
        "min" to "min",
    )

    private val UPRIGHT_FUNCS = setOf(
        "sin", "cos", "tan", "cot", "sec", "csc",
        "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh",
        "log", "ln", "lg", "exp", "det", "dim", "ker", "deg",
        "arg", "gcd", "lcm", "mod", "bmod", "pmod", "Pr", "rank", "tr", "span",
    )

    private val BLACKBOARD_BOLD: Map<String, String> = mapOf(
        "R" to "ℝ", "N" to "ℕ", "Z" to "ℤ", "Q" to "ℚ", "C" to "ℂ",
        "E" to "𝔼", "P" to "ℙ", "F" to "𝔽", "H" to "ℍ", "I" to "𝕀",
    )

    private val COMBINING_ACCENTS: Map<String, Char> = mapOf(
        "hat" to '\u0302',
        "widehat" to '\u0302',
        "bar" to '\u0304',
        "overline" to '\u0304',
        "vec" to '\u20D7',
        "tilde" to '\u0303',
        "widetilde" to '\u0303',
        "dot" to '\u0307',
        "ddot" to '\u0308',
    )

    fun parseTree(latex: String): List<MathNode> {
        if (latex.isBlank()) return emptyList()
        return try {
            val parser = Parser(latex.trim())
            parser.parseSeq(0, stopAt = null)
        } catch (_: Exception) {
            listOf(MathNode.Symbol(latex.trim()))
        }
    }

    fun formatInlineRuns(latex: String): List<MathInlineRun> {
        val nodes = parseTree(latex)
        val out = mutableListOf<MathInlineRun>()
        flattenInline(nodes, out, MathScriptKind.NORMAL)
        return mergeAdjacentRuns(out)
    }

    fun toPlainUnicode(latex: String): String {
        val nodes = parseTree(latex)
        return buildString {
            appendPlain(nodes, this)
        }.trim()
    }

    private fun flattenInline(nodes: List<MathNode>, out: MutableList<MathInlineRun>, script: MathScriptKind) {
        for (node in nodes) {
            when (node) {
                is MathNode.Symbol -> out.add(MathInlineRun(node.text, script, node.italic, node.bold))
                is MathNode.Group -> flattenInline(node.children, out, script)
                is MathNode.Frac -> {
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
                is MathNode.Sqrt -> {
                    if (node.index != null) {
                        flattenInline(node.index, out, MathScriptKind.SUPER)
                    }
                    out.add(MathInlineRun("√(", script))
                    flattenInline(node.radicand, out, script)
                    out.add(MathInlineRun(")", script))
                }
                is MathNode.Script -> {
                    flattenInline(node.base, out, script)
                    if (node.sub != null) flattenInline(node.sub, out, MathScriptKind.SUB)
                    if (node.sup != null) flattenInline(node.sup, out, MathScriptKind.SUPER)
                }
                is MathNode.BigOp -> {
                    out.add(MathInlineRun(node.symbol, script))
                    if (node.lower != null) flattenInline(node.lower, out, MathScriptKind.SUB)
                    if (node.upper != null) flattenInline(node.upper, out, MathScriptKind.SUPER)
                }
                is MathNode.Matrix -> {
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
            }
        }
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

    private fun appendPlain(nodes: List<MathNode>, sb: StringBuilder) {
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
                    if (node.index != null) {
                        appendPlain(node.index, sb)
                    }
                    sb.append("√(")
                    appendPlain(node.radicand, sb)
                    sb.append(')')
                }
                is MathNode.Script -> {
                    appendPlain(node.base, sb)
                    if (node.sub != null) {
                        sb.append('_')
                        val sub = buildString { appendPlain(node.sub, this) }
                        if (sub.length > 1) sb.append('{').append(sub).append('}') else sb.append(sub)
                    }
                    if (node.sup != null) {
                        sb.append('^')
                        val sup = buildString { appendPlain(node.sup, this) }
                        if (sup.length > 1) sb.append('{').append(sup).append('}') else sb.append(sup)
                    }
                }
                is MathNode.BigOp -> {
                    sb.append(node.symbol)
                    if (node.lower != null) {
                        sb.append('_')
                        appendPlain(node.lower, sb)
                    }
                    if (node.upper != null) {
                        sb.append('^')
                        appendPlain(node.upper, sb)
                    }
                }
                is MathNode.Matrix -> {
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
        }
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun parseSeq(depth: Int, stopAt: Char?): List<MathNode> {
            if (depth > MAX_DEPTH) return emptyList()
            val out = mutableListOf<MathNode>()
            while (pos < src.length) {
                val c = src[pos]
                if (stopAt != null && c == stopAt) {
                    pos++
                    break
                }
                if (c == '}' && stopAt == null) {
                    // Stray closing brace: consume to avoid looping.
                    pos++
                    continue
                }
                if (c.isWhitespace()) {
                    pos++
                    if (out.isNotEmpty()) {
                        val last = out.last()
                        if (last !is MathNode.Symbol || !last.text.endsWith(' ')) {
                            out.add(MathNode.Symbol(" "))
                        }
                    }
                    continue
                }
                if (c == '_' || c == '^') {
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
                    if (firstBase is MathNode.BigOp) {
                        out.add(firstBase.copy(lower = sub ?: firstBase.lower, upper = sup ?: firstBase.upper))
                    } else {
                        out.add(MathNode.Script(base, sub = sub, sup = sup))
                    }
                    continue
                }
                out.addAll(parseAtom(depth))
            }
            return out
        }

        private fun parseAtom(depth: Int): List<MathNode> {
            if (depth > MAX_DEPTH || pos >= src.length) return emptyList()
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
            if (depth > MAX_DEPTH) return emptyList()
            pos++ // consume '\'
            if (pos >= src.length) return listOf(MathNode.Symbol("\\"))
            val first = src[pos]
            if (!first.isLetter()) {
                pos++
                val sym = SYMBOLS[first.toString()] ?: first.toString()
                return listOf(MathNode.Symbol(sym))
            }
            val start = pos
            while (pos < src.length && src[pos].isLetter()) pos++
            val cmd = src.substring(start, pos)
            return when (cmd) {
                "left", "right", "bigl", "bigr", "Bigl", "Bigr", "limits", "nolimits" -> {
                    skipWs()
                    if (pos < src.length && (src[pos] == '.' || cmd == "left" || cmd == "right")) {
                        if (src[pos] == '.') {
                            pos++
                            return emptyList()
                        }
                    }
                    emptyList()
                }
                "frac", "dfrac", "tfrac", "cfrac" -> {
                    skipWs()
                    val num = parseGroupOrAtom(depth + 1)
                    skipWs()
                    val den = parseGroupOrAtom(depth + 1)
                    listOf(MathNode.Frac(num, den))
                }
                "sqrt" -> {
                    skipWs()
                    val index = if (pos < src.length && src[pos] == '[') {
                        pos++
                        parseSeq(depth + 1, stopAt = ']')
                    } else null
                    skipWs()
                    val rad = parseGroupOrAtom(depth + 1)
                    listOf(MathNode.Sqrt(rad, index))
                }
                "text", "textrm", "mathrm", "operatorname", "mbox" -> {
                    skipWs()
                    val txt = readBraceText()
                    listOf(MathNode.Symbol(txt, italic = false, bold = false))
                }
                "mathbf", "textbf", "bm", "boldsymbol" -> {
                    skipWs()
                    val txt = readBraceText()
                    listOf(MathNode.Symbol(txt, italic = false, bold = true))
                }
                "mathit", "textit" -> {
                    skipWs()
                    val txt = readBraceText()
                    listOf(MathNode.Symbol(txt, italic = true, bold = false))
                }
                "mathbb" -> {
                    skipWs()
                    val txt = readBraceText()
                    val mapped = txt.map { BLACKBOARD_BOLD[it.toString()] ?: it.toString() }.joinToString("")
                    listOf(MathNode.Symbol(mapped))
                }
                "mathcal" -> {
                    skipWs()
                    val txt = readBraceText()
                    listOf(MathNode.Symbol(txt, italic = true))
                }
                "begin" -> parseEnvironment(depth + 1)
                "end" -> {
                    skipWs()
                    readBraceText()
                    emptyList()
                }
                in COMBINING_ACCENTS -> {
                    skipWs()
                    val inner = parseGroupOrAtom(depth + 1)
                    val accent = COMBINING_ACCENTS[cmd] ?: '\u0302'
                    val text = buildString { appendPlain(inner, this) }.trim()
                    val accented = "$text$accent"
                    listOf(MathNode.Symbol(accented, italic = text.length == 1 && text[0].isLetter()))
                }
                in BIG_OPS -> {
                    listOf(MathNode.BigOp(BIG_OPS[cmd] ?: cmd))
                }
                in UPRIGHT_FUNCS -> {
                    listOf(MathNode.Symbol(cmd, italic = false))
                }
                in SYMBOLS -> {
                    listOf(MathNode.Symbol(SYMBOLS[cmd] ?: cmd))
                }
                else -> listOf(MathNode.Symbol(cmd))
            }
        }

        private fun parseEnvironment(depth: Int): List<MathNode> {
            skipWs()
            val env = readBraceText().trim()
            val endTag = "\\end{$env}"
            val endIdx = src.indexOf(endTag, pos)
            val body = if (endIdx >= 0) {
                val content = src.substring(pos, endIdx)
                pos = endIdx + endTag.length
                content
            } else {
                val content = src.substring(pos)
                pos = src.length
                content
            }
            val (left, right) = when (env) {
                "pmatrix" -> "(" to ")"
                "bmatrix" -> "[" to "]"
                "Bmatrix" -> "{" to "}"
                "vmatrix" -> "|" to "|"
                "Vmatrix" -> "‖" to "‖"
                "cases" -> "{" to ""
                else -> "" to ""
            }
            val rawRows = body.split("\\\\")
            val rows = mutableListOf<List<List<MathNode>>>()
            for (rawRow in rawRows) {
                val trimmedRow = rawRow.trim()
                if (trimmedRow.isEmpty()) continue
                val cells = trimmedRow.split('&').map { cell ->
                    Parser(cell.trim()).parseSeq(depth + 1, stopAt = null)
                }
                rows.add(cells)
            }
            return if (rows.isEmpty()) emptyList() else listOf(MathNode.Matrix(rows, left, right))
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
            pos++ // '{'
            var depth = 1
            val start = pos
            while (pos < src.length && depth > 0) {
                when (src[pos]) {
                    '\\' -> pos += 2
                    '{' -> { depth++; pos++ }
                    '}' -> { depth--; pos++ }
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
}
