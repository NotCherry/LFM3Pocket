@file:Suppress("ReturnCount", "LongParameterList")
package com.notcherry.lfm3pocket

/**
 * Cross-check of quality-OCR lines against the rough Mirage OCR of the same
 * frame (spec section 4.4). Agreement raises confidence; disagreement is
 * surfaced for the approval card, never resolved silently here.
 *
 * Normalisation folds case, whitespace, and punctuation only. Polish
 * diacritics are significant (`ż` vs `z` is a real disagreement), and any
 * difference in the digit sequence is a disagreement no matter how similar
 * the lines look overall: `12,50` vs `12,80` must never read as agreement.
 */
enum class OcrAgreement {
    AGREE,
    DISAGREE,
    PADDLE_ONLY,
    MIRAGE_ONLY,
}

data class OcrLineDiff(
    val paddle: PaddleOcrLine?,
    val mirage: MirageTextLine?,
    val agreement: OcrAgreement,
    /** Normalised-text similarity of the pair in 0..1; 0 for unpaired lines. */
    val similarity: Double,
) {
    val lowConfidence: Boolean get() = paddle?.isLowConfidence == true

    /** True when a human or the detail-crop path should look at this line. */
    val needsReview: Boolean
        get() = agreement != OcrAgreement.AGREE || lowConfidence
}

data class OcrCrossCheck(
    val diffs: List<OcrLineDiff>,
) {
    val agreeCount: Int get() = diffs.count { it.agreement == OcrAgreement.AGREE }
    val disagreeCount: Int get() = diffs.count { it.agreement == OcrAgreement.DISAGREE }
    val paddleOnlyCount: Int get() = diffs.count { it.agreement == OcrAgreement.PADDLE_ONLY }
    val mirageOnlyCount: Int get() = diffs.count { it.agreement == OcrAgreement.MIRAGE_ONLY }
    val needsReview: Boolean get() = diffs.any { it.needsReview }

    /** Every paired line agreed and nothing was left unpaired or uncertain. */
    val highConfidence: Boolean get() = diffs.isNotEmpty() && !needsReview
}

object PaddleOcrCrossCheck {
    /** Similarity at or above which a pair may count as agreement. */
    const val AGREE_SIMILARITY = 0.92

    /** Similarity below which lines are not paired at all. */
    const val PAIR_SIMILARITY = 0.60

    /**
     * Greedy best-similarity pairing, deterministic on ties (lower paddle
     * index, then lower Mirage index). Diffs come back in paddle reading
     * order with Mirage-only lines appended in Mirage order.
     */
    fun compare(
        paddleLines: List<PaddleOcrLine>,
        mirageLines: List<MirageTextLine>,
    ): OcrCrossCheck {
        val paddle = PaddleOcrLine.sanitize(paddleLines)
        val mirage = mirageLines.filter { it.text.isNotBlank() }
        val pairs = bestPairs(paddle, mirage)
        val pairedMirage = pairs.values.toSet()
        val diffs = ArrayList<OcrLineDiff>()
        for ((paddleIndex, line) in paddle.withIndex()) {
            val mirageIndex = pairs[paddleIndex]
            if (mirageIndex == null) {
                diffs.add(OcrLineDiff(line, null, OcrAgreement.PADDLE_ONLY, 0.0))
            } else {
                val other = mirage[mirageIndex]
                val similarity = similarity(line.text, other.text)
                diffs.add(
                    OcrLineDiff(line, other, agreementFor(line.text, other.text, similarity), similarity),
                )
            }
        }
        for ((mirageIndex, line) in mirage.withIndex()) {
            if (mirageIndex !in pairedMirage) {
                diffs.add(OcrLineDiff(null, line, OcrAgreement.MIRAGE_ONLY, 0.0))
            }
        }
        return OcrCrossCheck(diffs)
    }

    /** Convenience overload taking the text section of a Mirage record. */
    fun compare(paddleLines: List<PaddleOcrLine>, record: MirageRecord): OcrCrossCheck =
        compare(paddleLines, record.text)

    fun agreementFor(paddleText: String, mirageText: String, similarity: Double): OcrAgreement {
        if (digitsOf(paddleText) != digitsOf(mirageText)) return OcrAgreement.DISAGREE
        val paddle = normalize(paddleText)
        val mirage = normalize(mirageText)
        if (paddle == mirage) return OcrAgreement.AGREE
        // A diacritic-only difference is a real Polish disagreement even in
        // a long line where overall similarity stays above the threshold.
        if (stripPolishDiacritics(paddle) == stripPolishDiacritics(mirage)) {
            return OcrAgreement.DISAGREE
        }
        return if (similarity >= AGREE_SIMILARITY) {
            OcrAgreement.AGREE
        } else {
            OcrAgreement.DISAGREE
        }
    }

    /** Folds Polish diacritics to base letters; comparison helper only. */
    fun stripPolishDiacritics(text: String): String {
        val folded = StringBuilder(text.length)
        for (char in text) {
            folded.append(
                when (char) {
                    'ą' -> 'a'
                    'ć' -> 'c'
                    'ę' -> 'e'
                    'ł' -> 'l'
                    'ń' -> 'n'
                    'ó' -> 'o'
                    'ś' -> 's'
                    'ź', 'ż' -> 'z'
                    else -> char
                },
            )
        }
        return folded.toString()
    }

    /** Case/whitespace/punctuation-folded text; diacritics preserved. */
    fun normalize(text: String): String =
        text.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .replace(Regex(" +"), " ")

    /** Digit sequence only, for the exact-match rule on dates and prices. */
    fun digitsOf(text: String): String = text.filter { it.isDigit() }

    /** 1 - Levenshtein/maxLength over normalised text, in 0..1. */
    fun similarity(a: String, b: String): Double {
        val left = normalize(a)
        val right = normalize(b)
        if (left.isEmpty() && right.isEmpty()) return 1.0
        if (left.isEmpty() || right.isEmpty()) return 0.0
        val distance = levenshtein(left, right)
        return 1.0 - distance.toDouble() / maxOf(left.length, right.length)
    }

    /**
     * Character error rate of [hypothesis] against [reference] on raw text
     * (no normalisation: CER fixtures score diacritics and punctuation).
     * Empty reference scores 0 for an empty hypothesis, 1 otherwise.
     */
    fun charErrorRate(reference: String, hypothesis: String): Double {
        if (reference.isEmpty()) return if (hypothesis.isEmpty()) 0.0 else 1.0
        return levenshtein(reference, hypothesis).toDouble() / reference.length
    }

    private data class Candidate(
        val paddleIndex: Int,
        val mirageIndex: Int,
        val score: Double,
    )

    private fun bestPairs(
        paddle: List<PaddleOcrLine>,
        mirage: List<MirageTextLine>,
    ): Map<Int, Int> {
        val candidates = ArrayList<Candidate>()
        for ((paddleIndex, line) in paddle.withIndex()) {
            for ((mirageIndex, other) in mirage.withIndex()) {
                val score = similarity(line.text, other.text)
                if (score >= PAIR_SIMILARITY) {
                    candidates.add(Candidate(paddleIndex, mirageIndex, score))
                }
            }
        }
        candidates.sortWith(
            compareByDescending<Candidate> { it.score }
                .thenBy { it.paddleIndex }
                .thenBy { it.mirageIndex },
        )
        val pairs = LinkedHashMap<Int, Int>()
        val usedMirage = HashSet<Int>()
        for (candidate in candidates) {
            if (candidate.paddleIndex in pairs || candidate.mirageIndex in usedMirage) continue
            pairs[candidate.paddleIndex] = candidate.mirageIndex
            usedMirage.add(candidate.mirageIndex)
        }
        return pairs
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val substitution = previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, substitution)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }
}
