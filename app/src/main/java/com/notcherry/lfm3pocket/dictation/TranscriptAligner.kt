package com.notcherry.lfm3pocket.dictation

import kotlin.math.max
import kotlin.math.min

/**
 * Deterministic 4-step timestamp aligner mapping ASR word/token intervals onto
 * diarization speaker activity segments and stitching speaker turns.
 *
 * Pure Kotlin with zero Android dependencies so it can be exhaustively verified
 * on the JVM.
 */
object TranscriptAligner {
    const val UNKNOWN_SPEAKER_ID = "speaker_unknown"
    const val DEFAULT_COLLAR_MS = 350L
    const val DEFAULT_OVERLAP_RATIO = 0.40f
    const val DEFAULT_TURN_MERGE_GAP_MS = 1_200L
    const val DEFAULT_ISLAND_GAP_MS = 200L

    private data class WordAssignment(
        val word: TimedWord,
        var speakerId: String,
        val overlapSpeakerId: String?,
    )

    /**
     * Aligns [words] with [segments] into stitched [AlignedTurn]s ordered by timestamp.
     */
    fun align(
        words: List<TimedWord>,
        segments: List<DiarizationSegment>,
        collarMs: Long = DEFAULT_COLLAR_MS,
        overlapRatio: Float = DEFAULT_OVERLAP_RATIO,
        turnMergeGapMs: Long = DEFAULT_TURN_MERGE_GAP_MS,
        islandGapMs: Long = DEFAULT_ISLAND_GAP_MS,
    ): List<AlignedTurn> {
        val cleanWords = words
            .filter { it.text.isNotBlank() }
            .sortedWith(compareBy<TimedWord>({ it.startMs }, { it.endMs }))
        if (cleanWords.isEmpty()) return emptyList()

        val sortedSegments = segments.sortedWith(compareBy<DiarizationSegment>({ it.startMs }, { it.endMs }))

        // Step 1: Word-to-speaker overlap scoring + collar fallback
        val assigned = cleanWords.map { word ->
            assignWord(word, sortedSegments, collarMs, overlapRatio)
        }.toMutableList()

        // Step 2: Single-word island smoothing (preserve overlaps & isolated backchannels)
        if (assigned.size >= 3) {
            for (i in 1 until assigned.size - 1) {
                val prev = assigned[i - 1]
                val curr = assigned[i]
                val next = assigned[i + 1]
                if (curr.overlapSpeakerId != null) continue
                if (prev.speakerId == next.speakerId && curr.speakerId != prev.speakerId) {
                    val leftGap = curr.word.startMs - prev.word.endMs
                    val rightGap = next.word.startMs - curr.word.endMs
                    if (leftGap <= islandGapMs && rightGap <= islandGapMs) {
                        curr.speakerId = prev.speakerId
                    }
                }
            }
        }

        // Step 3 & 4: Merge consecutive words by speaker within turnMergeGapMs
        val turns = ArrayList<AlignedTurn>()
        var currentSpeaker = assigned[0].speakerId
        var currentStart = assigned[0].word.startMs
        var currentEnd = assigned[0].word.endMs
        var currentOverlap = assigned[0].overlapSpeakerId
        val buf = StringBuilder(assigned[0].word.text.trim())

        for (i in 1 until assigned.size) {
            val item = assigned[i]
            val gap = item.word.startMs - currentEnd
            val sameSpeaker = item.speakerId == currentSpeaker
            val sameOverlapState = item.overlapSpeakerId == currentOverlap
            if (sameSpeaker && sameOverlapState && gap <= turnMergeGapMs) {
                appendWord(buf, item.word.text.trim())
                currentEnd = max(currentEnd, item.word.endMs)
            } else {
                turns.add(
                    AlignedTurn(
                        speakerId = currentSpeaker,
                        startMs = currentStart,
                        endMs = currentEnd,
                        text = buf.toString(),
                        overlapSpeakerId = currentOverlap,
                    ),
                )
                currentSpeaker = item.speakerId
                currentStart = item.word.startMs
                currentEnd = item.word.endMs
                currentOverlap = item.overlapSpeakerId
                buf.setLength(0)
                buf.append(item.word.text.trim())
            }
        }
        turns.add(
            AlignedTurn(
                speakerId = currentSpeaker,
                startMs = currentStart,
                endMs = currentEnd,
                text = buf.toString(),
                overlapSpeakerId = currentOverlap,
            ),
        )
        return turns
    }

    private fun assignWord(
        word: TimedWord,
        segments: List<DiarizationSegment>,
        collarMs: Long,
        overlapRatio: Float,
    ): WordAssignment {
        if (segments.isEmpty()) {
            return WordAssignment(word, UNKNOWN_SPEAKER_ID, null)
        }
        val overlapBySpeaker = LinkedHashMap<String, Long>()
        for (seg in segments) {
            if (seg.endMs < word.startMs) continue
            if (seg.startMs > word.endMs) break
            val ovl = overlapDuration(word.startMs, word.endMs, seg.startMs, seg.endMs)
            if (ovl > 0L) {
                overlapBySpeaker[seg.speakerId] = (overlapBySpeaker[seg.speakerId] ?: 0L) + ovl
            }
        }

        if (overlapBySpeaker.isNotEmpty()) {
            val ranked = overlapBySpeaker.entries.sortedWith(
                compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key },
            )
            val primary = ranked[0].key
            val wordDur = max(1L, word.durationMs)
            val secondary = if (ranked.size >= 2) {
                val ratio = ranked[1].value.toFloat() / wordDur.toFloat()
                if (ratio >= overlapRatio) ranked[1].key else null
            } else {
                null
            }
            return WordAssignment(word, primary, secondary)
        }

        // Collar fallback: nearest segment within ±collarMs
        var bestSpeaker: String? = null
        var bestDist = Long.MAX_VALUE
        for (seg in segments) {
            val dist = when {
                word.endMs < seg.startMs -> seg.startMs - word.endMs
                word.startMs > seg.endMs -> word.startMs - seg.endMs
                else -> 0L
            }
            if (dist <= collarMs && dist < bestDist) {
                bestDist = dist
                bestSpeaker = seg.speakerId
            }
        }
        return WordAssignment(word, bestSpeaker ?: UNKNOWN_SPEAKER_ID, null)
    }

    private fun overlapDuration(aStart: Long, aEnd: Long, bStart: Long, bEnd: Long): Long {
        val lo = max(aStart, bStart)
        val hi = min(aEnd, bEnd)
        return if (hi > lo) hi - lo else 0L
    }

    private fun appendWord(sb: StringBuilder, token: String) {
        if (token.isEmpty()) return
        val noLeadingSpace = token.length == 1 && token[0] in ",.!?;:)]}"
        if (sb.isNotEmpty() && !noLeadingSpace) {
            sb.append(' ')
        }
        sb.append(token)
    }
}
