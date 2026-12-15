package com.notcherry.lfm3pocket

import java.util.regex.Pattern

/** Sentence/chunk rules aligned with tiny-voca `infer.sentences` / web worker.js. */
object TinyVocaSentenceSplit {
    private val WS = Pattern.compile("\\s+")
    private val TRAILING_WS_BOM = Pattern.compile("[\\s\\uFEFF]+$")
    private val TRAILING_QUOTES = Pattern.compile("[\"'”’)\\]»]+$")
    private val PUNCT_IN_WORD = Pattern.compile(".*[.!?…,;:].*")
    private val SENTENCE = Pattern.compile("(?<=[.!?…][\"')\\]]?)\\s+(?=[\"'(\\[]?[A-Z0-9])")
    private val ABBR = Pattern.compile(
        "(?i)(?:\\b(?:mr|mrs|ms|dr|prof|sr|jr|st|vs|etc|no|inc|ltd|co|e\\.g|i\\.e|a\\.m|p\\.m)" +
            "|\\b[A-Z])\\.$",
    )
    private val CLAUSE = Pattern.compile("(?<=[,;:—])\\s+")
    private val SPACE = Pattern.compile(" ")

    @JvmStatic
    fun finished(text: String): String {
        val body = TRAILING_WS_BOM.matcher(text).replaceAll("")
        if (body.isEmpty()) return text
        val words = WS.split(body)
        val last = words[words.size - 1]
        val marked = if (last.chars().anyMatch(Character::isLetterOrDigit)) {
            PUNCT_IN_WORD.matcher(TRAILING_QUOTES.matcher(last).replaceAll("")).matches()
        } else {
            last.indexOf('.') >= 0 ||
                last.indexOf('!') >= 0 ||
                last.indexOf('?') >= 0 ||
                last.indexOf('…') >= 0 ||
                ",;:".contains(last)
        }
        return if (marked) text else "$body."
    }

    @JvmStatic
    fun sentences(text: String): List<String> {
        val normalized = WS.matcher(text).replaceAll(" ").trim { it <= ' ' }
        if (normalized.isEmpty()) return emptyList()
        val rough = SENTENCE.split(normalized)
        val parts = ArrayList<String>()
        var current = ""
        for (piece in rough) {
            current = if (current.isEmpty()) piece else "$current $piece"
            if (!ABBR.matcher(current).find()) {
                parts.add(current)
                current = ""
            }
        }
        if (current.isNotEmpty()) parts.add(current)
        return parts.filter { it.chars().anyMatch(Character::isLetterOrDigit) }
    }

    @JvmStatic
    fun shrinkForTokens(sentence: String, tokenBudget: Int): List<String> {
        val phones = TinyVocaPhonemizerBridge.phonemize(sentence)
        return when {
            phones == null -> emptyList()
            phones.ids.size <= tokenBudget -> listOf(sentence)
            else -> splitOverBudget(sentence, tokenBudget)
        }
    }

    private fun splitOverBudget(sentence: String, tokenBudget: Int): List<String> {
        val clauses = CLAUSE.split(sentence)
        if (clauses.size > 1) {
            return clauses.flatMap { shrinkForTokens(it, tokenBudget) }
        }
        val words = SPACE.split(sentence)
        return if (words.size < 2) {
            emptyList()
        } else {
            val half = (words.size + 1) / 2
            val first = words.sliceArray(0 until half).joinToString(" ")
            val second = words.sliceArray(half until words.size).joinToString(" ")
            shrinkForTokens(first, tokenBudget) + shrinkForTokens(second, tokenBudget)
        }
    }
}
