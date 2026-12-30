package com.notcherry.lfm3pocket

import java.util.Locale

/**
 * Grounded citations for vault/PDF answers (spec §1): every answer that
 * claims to come from the user's notes or an attached PDF must carry a
 * verbatim quote, and the quote is verified programmatically against the
 * retrieved fragment before it is shown as true. A quote that is not in
 * the source is rejected; an answer with no verified quote becomes an
 * explicit "not found" instead of model memory dressed up as a citation.
 *
 * Canonical citation line the model is asked to emit, one per claim:
 * `[cite: notes/trip.md#Budget] "verbatim quote from the note"`
 * `[cite: contract.pdf p.3] "verbatim quote from the page"`
 * The page part is optional and only trusted when retrieval knows it;
 * the displayed source always comes from the retrieved fragment, never
 * from the model's label alone.
 */
sealed interface CitationSource {
    /** Human label for the citation card: path (+ heading) or file (+ page). */
    val label: String

    data class Note(val path: String, val heading: String? = null) : CitationSource {
        override val label: String
            get() = if (heading.isNullOrBlank()) path else "$path § $heading"
    }

    data class Pdf(val fileName: String, val page: Int? = null) : CitationSource {
        override val label: String
            get() = if (page == null) fileName else "$fileName p.$page"
    }
}

/** One retrieved piece of source text an answer may quote from. */
data class SourceFragment(val source: CitationSource, val text: String)

/** A citation whose quote was found verbatim (normalized) in its source. */
data class VerifiedCitation(val source: CitationSource, val quote: String)

enum class GateDecision { ANSWER, NOT_FOUND }

data class GateResult(
    val decision: GateDecision,
    /** Answer with rejected citation lines removed; empty on [GateDecision.NOT_FOUND]. */
    val answer: String,
    val verified: List<VerifiedCitation>,
    val rejected: Int,
)

object GroundedCitations {
    /** Shorter quotes verify against almost anything; they prove nothing (except exact standalone codes). */
    const val MIN_QUOTE_CHARS = 12
    const val MIN_EXACT_NUMERIC_CHARS = 5
    const val MIN_EXACT_ALNUM_CHARS = 4
    const val MAX_CITATIONS = 5

    private val CITATION_LINE =
        Regex("""^\s*(?:>\s*|[-*]\s+)?\[cite:\s*([^\]]+)]\s*["“„](.+)["”]\s*[.;]?\s*$""")
    private val WHITESPACE = Regex("""\s+""")
    private val ELLIPSIS = Regex("""…|\.\.\.""")
    private val WORD = Regex("""[\p{L}\p{N}]+""")
    private val HEADING = Regex("""^#{1,6}\s+(.+?)\s*#*\s*$""")

    /**
     * Normalization for quote matching: case, whitespace runs, curly
     * quotes and markdown emphasis must not break an otherwise verbatim
     * quote copied from a note or a PDF text layer.
     */
    fun normalize(text: String): String =
        text.lowercase(Locale.ROOT)
            .replace('“', '"').replace('”', '"')
            .replace('‘', '\'').replace('’', '\'')
            .replace("*", "").replace("_", "").replace("`", "")
            .replace(WHITESPACE, " ")
            .trim()

    /**
     * True when [quote] occurs in [sourceText] after normalization.
     * An ellipsis may join two verbatim segments, but every segment must
     * occur in order and the total quoted text must clear [MIN_QUOTE_CHARS].
     */
    fun quoteVerifies(quote: String, sourceText: String): Boolean {
        val segments = quote.split(ELLIPSIS).map { normalize(it) }.filter { it.isNotEmpty() }
        val haystack = normalize(sourceText)
        var from = 0
        var total = 0
        var ok = segments.isNotEmpty()
        for (segment in segments) {
            val at = if (ok) haystack.indexOf(segment, from) else -1
            if (at < 0) {
                ok = false
            } else {
                from = at + segment.length
                total += segment.length
            }
        }
        val exactTokenMatch = segments.size == 1 && matchesExactCodeToken(segments[0], haystack)
        return (ok && total >= MIN_QUOTE_CHARS) || exactTokenMatch
    }

    /** Citation lines parsed from an answer, in order, with raw labels. */
    fun parseCitations(answer: String): List<Pair<String, String>> =
        answer.lines().mapNotNull { line ->
            CITATION_LINE.matchEntire(line)?.let { it.groupValues[1].trim() to it.groupValues[2].trim() }
        }

    /** Answer text without citation lines (the UI renders those as cards). */
    fun stripCitationLines(answer: String): String =
        answer.lines()
            .filter { CITATION_LINE.matchEntire(it) == null }
            .joinToString("\n")
            .trim()

    /**
     * The gate: keep only citations whose quote verifies against a
     * retrieved fragment with a matching source label. No retrieved
     * fragment, or no verified citation, means NOT_FOUND — the caller
     * shows its localized "not found in vault/PDF" instead of the answer.
     */
    fun gate(answer: String, fragments: List<SourceFragment>): GateResult {
        val usable = fragments.filter { it.text.isNotBlank() }
        val verified = ArrayList<VerifiedCitation>()
        var rejected = 0
        val keptLines = ArrayList<String>()
        for (line in answer.lines()) {
            val match = CITATION_LINE.matchEntire(line)
            val hit = match?.let {
                verifyOne(it.groupValues[1].trim(), it.groupValues[2].trim(), usable)
            }
            when {
                match == null -> keptLines.add(line)
                hit == null || verified.size >= MAX_CITATIONS -> rejected++
                else -> {
                    if (verified.none { it.source.label == hit.source.label && it.quote == hit.quote }) {
                        verified.add(hit)
                    }
                    keptLines.add(line)
                }
            }
        }
        val cleaned = keptLines.joinToString("\n").trim()
        return if (usable.isEmpty() || verified.isEmpty()) {
            GateResult(GateDecision.NOT_FOUND, "", emptyList(), rejected)
        } else {
            GateResult(GateDecision.ANSWER, cleaned, verified, rejected)
        }
    }

    private fun verifyOne(
        label: String,
        quote: String,
        fragments: List<SourceFragment>,
    ): VerifiedCitation? =
        fragments.firstOrNull { labelMatches(it.source, label) && quoteVerifies(quote, it.text) }
            ?.let { VerifiedCitation(it.source, quote) }

    /**
     * The model's label must name the retrieved source: exact note path
     * (optionally `#heading` / `§ heading`) or PDF file name (optionally
     * `p.N`). A bare basename also matches a note path, because small
     * models drop folders; the quote still has to verify.
     */
    internal fun labelMatches(source: CitationSource, label: String): Boolean {
        val wanted = normalize(label)
        return when (source) {
            is CitationSource.Note -> {
                val path = normalize(source.path)
                val base = path.substringAfterLast('/')
                wanted == path || wanted.startsWith("$path#") || wanted.startsWith("$path §") ||
                    wanted == base || wanted.startsWith("$base#") || wanted.startsWith("$base §")
            }
            is CitationSource.Pdf -> {
                val name = normalize(source.fileName)
                wanted == name || wanted.startsWith("$name p.") || wanted.startsWith("$name p ") ||
                    wanted.startsWith("$name, p.") || wanted.startsWith("$name, p ") ||
                    wanted.startsWith("$name#")
            }
        }
    }

    /** Nearest markdown heading at or before [lineNumber] (1-based), if any. */
    fun headingAbove(lines: List<String>, lineNumber: Int): String? {
        var heading: String? = null
        val last = minOf(lineNumber, lines.size)
        for (i in 0 until last) {
            HEADING.matchEntire(lines[i].trim())?.let { heading = it.groupValues[1].trim() }
        }
        return heading?.takeIf { it.isNotEmpty() }
    }

    /**
     * Retrieval relevance: fraction of distinct query terms (≥3 chars)
     * present in [text]. Filename-only or off-topic fragments score low
     * and must not ground an answer on their own.
     */
    fun relevanceScore(query: String, text: String): Double {
        val terms = WORD.findAll(normalize(query)).map { it.value }
            .filter { it.length >= 3 }.toSet()
        if (terms.isEmpty()) return 0.0
        val haystack = normalize(text)
        return terms.count { haystack.contains(it) }.toDouble() / terms.size
    }

    fun isRelevant(query: String, text: String): Boolean = relevanceScore(query, text) >= 0.5
}

private val NOT_FOUND_REFUSAL_PHRASES = Regex(
    "\\b(?:" +
        "could not find|couldn't find|cannot find|can't find|" +
        "did not find|didn't find|not found|not mentioned|" +
        "nie znalazłem|nie znalazłam|nie znaleziono" +
        ")\\b",
    RegexOption.IGNORE_CASE,
)

/**
 * True when an uncited reply explicitly states that the requested fact was not found
 * (content-description negations like "does not contain" / "nie zawiera" are excluded
 * so valid negated facts quoted from a document are preserved).
 */
internal fun looksLikeGroundedNotFound(answer: String): Boolean =
    answer.isNotBlank() && NOT_FOUND_REFUSAL_PHRASES.containsMatchIn(answer)

/**
 * Allows short exact whole-token codes/numbers to verify (e.g. "44917", "KIWI-5591", "A1B2")
 * while rejecting ubiquitous 4-digit years/numbers like "2025" or "1000".
 */
private fun matchesExactCodeToken(token: String, haystack: String): Boolean {
    val hasDigit = token.any { it.isDigit() }
    val hasLetter = token.any { it.isLetter() }
    val eligible = !token.contains(' ') && (
        (hasDigit && hasLetter && token.length >= GroundedCitations.MIN_EXACT_ALNUM_CHARS) ||
            (hasDigit && !hasLetter && token.length >= GroundedCitations.MIN_EXACT_NUMERIC_CHARS)
        )
    return eligible &&
        Regex("(?<![\\p{L}\\p{N}])${Regex.escape(token)}(?![\\p{L}\\p{N}])").containsMatchIn(haystack)
}
