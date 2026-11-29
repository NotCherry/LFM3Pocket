package com.notcherry.lfm3pocket

/** Sanitizes user text into a safe SQLite FTS4 MATCH expression (prefix terms, quoted). */
object HistoryFtsQuery {
    /** Splits on whitespace and punctuation so query tokens align with FTS token boundaries (e.g. `e-mail` → `e`, `mail`). */
    private val TERM_SPLIT = Regex("""[^\p{L}\p{N}_]+""")

    const val SNIPPET_HIGHLIGHT_START = '\uE000'
    const val SNIPPET_HIGHLIGHT_END = '\uE001'

    /**
     * Returns a MATCH expression, or null when the input has no searchable terms.
     * Each term is double-quoted with a `*` suffix for prefix match.
     */
    @JvmStatic
    fun toMatchExpression(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val terms = raw.trim().split(TERM_SPLIT).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return null
        return terms.joinToString(" ") { term -> "\"$term\"*" }
    }
}