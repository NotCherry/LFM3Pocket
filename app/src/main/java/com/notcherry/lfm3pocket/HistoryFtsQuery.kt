package com.notcherry.lfm3pocket

/** Sanitizes user text into a safe SQLite FTS4 MATCH expression (prefix terms, quoted). */
object HistoryFtsQuery {
    private val TERM_SPLIT = Regex("""\s+""")
    private val UNSAFE_TERM = Regex("""[^\p{L}\p{N}_]+""")

    const val SNIPPET_HIGHLIGHT_START = '\uE000'
    const val SNIPPET_HIGHLIGHT_END = '\uE001'

    /**
     * Returns a MATCH expression, or null when the input has no searchable terms.
     * Each surviving token is double-quoted with internal quotes escaped and suffixed with `*` for prefix match.
     */
    @JvmStatic
    fun toMatchExpression(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val terms = raw.trim().split(TERM_SPLIT).mapNotNull { token ->
            val cleaned = token.replace(UNSAFE_TERM, "").trim()
            if (cleaned.isEmpty()) return@mapNotNull null
            "\"${cleaned.replace("\"", "\"\"")}\"*"
        }
        if (terms.isEmpty()) return null
        return terms.joinToString(" ")
    }
}