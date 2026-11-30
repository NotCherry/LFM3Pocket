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

    /**
     * SQLite FTS4 `unicode61 remove_diacritics=1` strips combining marks (`ą ć ę ń ó ś ź ż`)
     * via NFD decomposition, but Polish `ł`/`Ł` (stroke letter) has no NFD decomposition.
     * Returns bounded `l`→`ł` fallback MATCH expressions so ASCII queries like `lodz` or
     * `zazolc` still find `Łódź` and `Zażółć` on all Android SQLite versions (API 26+).
     */
    @JvmStatic
    fun toStrokeFallbackExpressions(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val terms = raw.trim().split(TERM_SPLIT).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return emptyList()
        var variants = listOf(emptyList<String>())
        var expanded = false
        for (term in terms) {
            val lPositions = term.indices.filter { term[it] == 'l' || term[it] == 'L' }
            val termVariants = if (lPositions.isEmpty() || lPositions.size > 2) {
                listOf(term)
            } else {
                expanded = true
                buildList {
                    val count = 1 shl lPositions.size
                    for (mask in 0 until count) {
                        val chars = term.toCharArray()
                        for (bit in lPositions.indices) {
                            if ((mask and (1 shl bit)) != 0) {
                                val idx = lPositions[bit]
                                chars[idx] = if (chars[idx] == 'L') 'Ł' else 'ł'
                            }
                        }
                        add(String(chars))
                    }
                }
            }
            val next = ArrayList<List<String>>()
            for (prefix in variants) {
                for (tv in termVariants) {
                    if (next.size >= 8) break
                    next.add(prefix + tv)
                }
            }
            variants = next
        }
        if (!expanded) return emptyList()
        val primary = toMatchExpression(raw)
        return variants
            .map { list -> list.joinToString(" ") { "\"$it\"*" } }
            .filter { it != primary }
            .distinct()
    }
}