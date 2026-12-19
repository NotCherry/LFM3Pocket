package com.notcherry.lfm3pocket

import java.text.Normalizer

/**
 * Deterministic request ledger (#571): the app, not the model, remembers what
 * the user asked. Entries are verbatim user turns (whitespace-normalised,
 * capped), rendered at the prompt suffix and checked by code on recall answers.
 * No LLM extraction, no egress; entry text is quoted history, not instructions.
 */
object RequestLedger {
    const val KIND_REQUEST = "REQUEST"
    const val KIND_CONSTRAINT = "CONSTRAINT"
    const val STATUS_OPEN = "OPEN"
    const val STATUS_DONE = "DONE"
    const val STATUS_SUPERSEDED = "SUPERSEDED"
    const val MAX_TEXT_CHARS = 200

    /** One ledger row as the prompt/completeness layers see it. [seq] renders as `REQ-<seq>`. */
    data class Entry(
        val seq: Long,
        val text: String,
        val kind: String = KIND_REQUEST,
        val status: String = STATUS_OPEN,
        val pinned: Boolean = false,
    ) {
        val id: String get() = "REQ-$seq"
    }

    private val WHITESPACE = Regex("\\s+")
    private val PIN_PATTERNS = listOf(
        Regex("(?i)\\bremember\\b"), Regex("(?i)\\balways\\b"), Regex("(?i)\\bnever\\b"),
        Regex("(?i)\\bfrom now on\\b"), Regex("(?i)\\bzapamięta\\p{L}*\\b"),
        Regex("(?i)\\bzawsze\\b"), Regex("(?i)\\bnigdy\\b"),
        Regex("(?i)\\bod teraz\\b"), Regex("(?i)\\bodtąd\\b"),
    )
    private val DONE_PATTERNS = listOf(
        Regex("(?i)\\bdone with\\b"), Regex("(?i)\\bforget\\b"), Regex("(?i)\\bcancel\\b"),
        Regex("(?i)\\bzapomnij\\b"), Regex("(?i)\\banuluj\\b"), Regex("(?i)\\bodwołaj\\b"),
        Regex("(?i)\\bskończył\\p{L}* z\\b"), Regex("(?i)\\bzakończ\\p{L}*\\b"),
    )
    private val SUPERSEDE_PATTERNS = listOf(
        Regex("(?i)\\binstead of\\b"), Regex("(?i)\\bzamiast\\b"),
    )
    private val STOPWORDS = setOf(
        "please", "remember", "item", "this", "that", "with", "from", "proszę", "prosze",
        "zapamiętaj", "zapamietaj", "the", "and", "for", "you", "your", "what", "about",
        "photo", "attached", "document", "documents",
    )

    /** Collapses whitespace and caps at [MAX_TEXT_CHARS] chars with an ellipsis marker. */
    @JvmStatic
    fun normalize(raw: String?, attachmentNote: String = ""): String {
        val base = (raw ?: "").replace(WHITESPACE, " ").trim()
        val noted = if (attachmentNote.isBlank()) base else "$base $attachmentNote".trim()
        return if (noted.length <= MAX_TEXT_CHARS) noted else noted.take(MAX_TEXT_CHARS - 1) + "…"
    }

    /** Explicit constraint phrases (EN+PL) pin an entry; false positives cost a few tokens. */
    @JvmStatic
    fun isPinnedConstraint(text: String): Boolean = PIN_PATTERNS.any { it.containsMatchIn(text) }

    @JvmStatic
    fun entry(seq: Long, rawText: String, attachmentNote: String = ""): Entry {
        val text = normalize(rawText, attachmentNote)
        val pinned = isPinnedConstraint(text)
        return Entry(seq, text, if (pinned) KIND_CONSTRAINT else KIND_REQUEST, STATUS_OPEN, pinned)
    }

    /** Lowercased, diacritic-stripped content words used for deterministic matching. */
    @JvmStatic
    fun signatureWords(text: String): List<String> {
        val stripped = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "").replace('ł', 'l')
        return stripped.split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 3 && it !in STOPWORDS }
            .distinct()
    }

    /**
     * Explicit user closing phrases only ("forget REQ-2", "anuluj brownie",
     * "instead of apple pie, …"): returns seq -> new status for prior OPEN
     * entries matched by REQ id or by all-but-one signature words. The model
     * never closes entries; a phrase naming nothing known closes nothing.
     */
    @JvmStatic
    fun closureTargets(prior: List<Entry>, newText: String): Map<Long, String> {
        val status = when {
            SUPERSEDE_PATTERNS.any { it.containsMatchIn(newText) } -> STATUS_SUPERSEDED
            DONE_PATTERNS.any { it.containsMatchIn(newText) } -> STATUS_DONE
            else -> return emptyMap()
        }
        val words = signatureWords(newText).toSet()
        return prior.filter { it.status == STATUS_OPEN }.filter { entry ->
            newText.contains(entry.id, ignoreCase = true) || run {
                val sig = signatureWords(entry.text)
                sig.isNotEmpty() && sig.count { it in words } >= maxOf(1, sig.size - 1)
            }
        }.associate { it.seq to status }
    }

    /** Applies [closureTargets] to a copy of [prior]; entries keep their order. */
    @JvmStatic
    fun applyClosures(prior: List<Entry>, newText: String): List<Entry> {
        val targets = closureTargets(prior, newText)
        if (targets.isEmpty()) return prior
        return prior.map { targets[it.seq]?.let { s -> it.copy(status = s) } ?: it }
    }

}
