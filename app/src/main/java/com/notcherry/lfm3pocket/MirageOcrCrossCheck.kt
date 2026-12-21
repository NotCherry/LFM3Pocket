@file:Suppress(
    "ReturnCount", "CyclomaticComplexMethod", "TooManyFunctions",
    "LoopWithTooManyJumpStatements", "LongParameterList",
    "TooGenericExceptionCaught", "SwallowedException",
)
package com.notcherry.lfm3pocket

import java.text.Normalizer

/** Agreement between the two independent readers (issue #583 PR4). */
enum class CrossCheckVerdict { AGREE, REVIEW, DISAGREE, NO_REFERENCE, NO_TRANSCRIPTION }

/** Per-line agreement: best Mirage OCR line for one transcription line. */
data class LineCrossCheck(
    val lineIndex: Int,
    val line: String,
    /** Character error rate vs the best-matching OCR line; 1.0 = no match. */
    val cer: Double,
    val bestOcrLine: String?,
    val alreadyUncertain: Boolean,
) {
    val needsUncertaintyMark: Boolean
        get() = cer > MirageOcrCrossCheck.LINE_REVIEW_CER && !alreadyUncertain
}

/**
 * Dual-reader cross-check (issue #583 PR4): Mirage OCR lines vs the Omni
 * detail transcription. Deterministic diffing decides; neither model grades
 * itself. Agreement means high confidence, disagreement marks `[?]` spans /
 * asks the user instead of silently picking a winner.
 *
 * CER = Levenshtein distance / reference length, reference = Mirage OCR
 * (the eval metric from the streaming-camera report). Normalisation is
 * conservative: Unicode NFC, case-folded, whitespace collapsed — diacritics
 * and punctuation stay, because dropping ą/ł would hide exactly the Polish
 * OCR errors this check exists to catch.
 */
object MirageOcrCrossCheck {
    const val AGREE_CER = 0.10
    const val REVIEW_CER = 0.30
    const val LINE_REVIEW_CER = 0.30

    /** DP is O(n*m); past this both sides truncate and [Result.truncated] says so. */
    const val MAX_COMPARE_CHARS = 4000

    data class Result(
        val verdict: CrossCheckVerdict,
        /** CER of transcription vs Mirage OCR; null when a side is empty. */
        val cer: Double?,
        /** 1 - distance/max length, in 0..1; null when a side is empty. */
        val similarity: Double?,
        val lines: List<LineCrossCheck>,
        /** OCR lines no transcription line came close to (possibly dropped text). */
        val unmatchedOcrLines: List<String>,
        val truncated: Boolean,
    )

    fun compare(
        transcriptionLines: List<String>,
        mirageOcrLines: List<String>,
    ): Result {
        val transcription = transcriptionLines.map { it.trim() }.filter { it.isNotEmpty() }
        val ocr = mirageOcrLines.map { it.trim() }.filter { it.isNotEmpty() }
        if (transcription.isEmpty()) {
            return Result(CrossCheckVerdict.NO_TRANSCRIPTION, null, null,
                emptyList(), ocr, false)
        }
        if (ocr.isEmpty()) {
            return Result(CrossCheckVerdict.NO_REFERENCE, null, null,
                emptyList(), emptyList(), false)
        }
        val reference = normalize(ocr.joinToString("\n"))
        val hypothesis = normalize(transcription.joinToString("\n"))
        val truncated = reference.length > MAX_COMPARE_CHARS ||
            hypothesis.length > MAX_COMPARE_CHARS
        val distance = levenshtein(
            reference.take(MAX_COMPARE_CHARS),
            hypothesis.take(MAX_COMPARE_CHARS),
        )
        val cer = distance.toDouble() / maxOf(1, reference.length)
        val similarity = 1.0 - distance.toDouble() /
            maxOf(reference.length, hypothesis.length, 1)
        val lineChecks = transcription.mapIndexed { index, line ->
            lineCheck(index, line, ocr)
        }
        val matched = lineChecks.mapNotNull { it.bestOcrLine }.toSet()
        return Result(
            verdict = when {
                cer <= AGREE_CER -> CrossCheckVerdict.AGREE
                cer <= REVIEW_CER -> CrossCheckVerdict.REVIEW
                else -> CrossCheckVerdict.DISAGREE
            },
            cer = cer,
            similarity = similarity.coerceIn(0.0, 1.0),
            lines = lineChecks,
            unmatchedOcrLines = ocr.filter { line ->
                line !in matched &&
                    lineChecks.all { check -> lineCer(check.line, line) > LINE_REVIEW_CER }
            },
            truncated = truncated,
        )
    }

    /**
     * Transcription lines with ` [?]` appended where the readers disagree
     * and the model did not already mark uncertainty. Lines are never
     * rewritten to the OCR reading: disagreement is shown, not resolved.
     */
    fun annotateUncertain(
        transcriptionLines: List<String>,
        mirageOcrLines: List<String>,
    ): List<String> {
        val result = compare(transcriptionLines, mirageOcrLines)
        if (result.verdict == CrossCheckVerdict.NO_REFERENCE ||
            result.verdict == CrossCheckVerdict.NO_TRANSCRIPTION
        ) {
            return transcriptionLines
        }
        val flagged = result.lines.filter { it.needsUncertaintyMark }
            .map { it.lineIndex }.toSet()
        var keptIndex = -1
        return transcriptionLines.map { raw ->
            if (raw.isBlank()) return@map raw
            keptIndex++
            if (keptIndex in flagged) raw.trimEnd() + " [?]" else raw
        }
    }

    /** CER of [hypothesis] against [reference], both normalised first. */
    fun cer(reference: String, hypothesis: String): Double {
        val ref = normalize(reference)
        if (ref.isEmpty()) return if (normalize(hypothesis).isEmpty()) 0.0 else 1.0
        return levenshtein(
            ref.take(MAX_COMPARE_CHARS),
            normalize(hypothesis).take(MAX_COMPARE_CHARS),
        ).toDouble() / ref.length
    }

    fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFC)
            .lowercase()
            .replace(Regex("""\s+"""), " ")
            .trim()

    private fun lineCheck(index: Int, line: String, ocr: List<String>): LineCrossCheck {
        var best: String? = null
        var bestCer = Double.MAX_VALUE
        for (ocrLine in ocr) {
            val value = lineCer(line, ocrLine)
            if (value < bestCer) {
                bestCer = value
                best = ocrLine
            }
        }
        return LineCrossCheck(
            lineIndex = index,
            line = line,
            cer = if (best == null) 1.0 else bestCer,
            bestOcrLine = best,
            alreadyUncertain = line.contains("[?]"),
        )
    }

    /** Symmetric line CER: denominator is the longer side, so splits merge. */
    private fun lineCer(a: String, b: String): Double {
        val left = normalize(a)
        val right = normalize(b)
        val longest = maxOf(left.length, right.length)
        if (longest == 0) return 0.0
        return levenshtein(left, right).toDouble() / longest
    }

    /** Two-row Levenshtein over chars; inputs are length-capped by callers. */
    internal fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val substitution = previous[j - 1] +
                    if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(
                    previous[j] + 1,
                    current[j - 1] + 1,
                    substitution,
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }
}
