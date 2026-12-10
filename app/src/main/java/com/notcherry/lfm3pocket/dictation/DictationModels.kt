package com.notcherry.lfm3pocket.dictation

/**
 * Core domain models for Hanami's on-device multi-person dictation, diarization,
 * speaker enrollment, and file export pipeline.
 */
data class TimedWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val confidence: Float = 1.0f,
) {
    init {
        require(startMs >= 0L) { "startMs must be >= 0" }
        require(endMs >= startMs) { "endMs ($endMs) must be >= startMs ($startMs)" }
    }

    val durationMs: Long get() = endMs - startMs
}

data class DiarizationSegment(
    val speakerId: String,
    val startMs: Long,
    val endMs: Long,
) {
    init {
        require(speakerId.isNotBlank()) { "speakerId must not be blank" }
        require(startMs >= 0L) { "startMs must be >= 0" }
        require(endMs >= startMs) { "endMs ($endMs) must be >= startMs ($startMs)" }
    }

    val durationMs: Long get() = endMs - startMs
}

data class AlignedTurn(
    val speakerId: String,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val overlapSpeakerId: String? = null,
    val isProvisional: Boolean = false,
) {
    init {
        require(speakerId.isNotBlank()) { "speakerId must not be blank" }
        require(startMs >= 0L) { "startMs must be >= 0" }
        require(endMs >= startMs) { "endMs ($endMs) must be >= startMs ($startMs)" }
    }
}

data class SpeakerEmbeddingSegment(
    val startMs: Long,
    val endMs: Long,
    val embedding: FloatArray,
    val isOverlap: Boolean = false,
    /** Actual clean speech duration fed into the embedder (excludes silence gaps between spans). */
    val effectiveDurationMs: Long = (endMs - startMs).coerceAtLeast(0L),
) {
    val durationMs: Long get() = endMs - startMs

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SpeakerEmbeddingSegment) return false
        return startMs == other.startMs &&
            endMs == other.endMs &&
            isOverlap == other.isOverlap &&
            effectiveDurationMs == other.effectiveDurationMs &&
            embedding.contentEquals(other.embedding)
    }

    override fun hashCode(): Int {
        var result = startMs.hashCode()
        result = 31 * result + endMs.hashCode()
        result = 31 * result + embedding.contentHashCode()
        result = 31 * result + isOverlap.hashCode()
        result = 31 * result + effectiveDurationMs.hashCode()
        return result
    }
}

data class EnrolledVoiceprint(
    val profileId: String,
    val displayName: String,
    val embedding: FloatArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EnrolledVoiceprint) return false
        return profileId == other.profileId &&
            displayName == other.displayName &&
            embedding.contentEquals(other.embedding)
    }

    override fun hashCode(): Int {
        var result = profileId.hashCode()
        result = 31 * result + displayName.hashCode()
        result = 31 * result + embedding.contentHashCode()
        return result
    }
}

enum class ExportFormat(
    val extension: String,
    val mimeType: String,
    val label: String,
) {
    SRT("srt", "application/x-subrip", "SRT (.srt)"),
    WEBVTT("vtt", "text/vtt", "WebVTT (.vtt)"),
    AUDACITY_LABELS("txt", "text/plain", "Audacity (.txt)"),
    MARKDOWN("md", "text/markdown", "Markdown (.md)"),
    CSV("csv", "text/csv", "CSV (.csv)"),
    JSON("json", "application/json", "JSON (.json)"),
}

data class ExportOptions(
    val includeSpeakerNames: Boolean = true,
    val includeOverlapTags: Boolean = true,
    val includeHeader: Boolean = true,
)

enum class ThermalExecutionMode(
    val maxThreads: Int,
    val liveChunkWindowMs: Long,
    val runLiveEmbeddings: Boolean,
    val runLiveAsr: Boolean,
) {
    NORMAL(maxThreads = 4, liveChunkWindowMs = 2_500L, runLiveEmbeddings = true, runLiveAsr = true),
    THROTTLED(maxThreads = 2, liveChunkWindowMs = 5_000L, runLiveEmbeddings = false, runLiveAsr = true),
    RECORD_ONLY(maxThreads = 1, liveChunkWindowMs = 0L, runLiveEmbeddings = false, runLiveAsr = false),
}
