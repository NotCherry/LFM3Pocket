package com.notcherry.lfm3pocket.dictation

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * End-to-end on-device neural speaker diarization orchestrator (ADR 0066):
 *
 * 1. Runs `pyannote-segmentation-3.0` (`PyannoteSegmentationEngine`) in 10 s / 5 s sliding
 *    windows and closes its ONNX session immediately.
 * 2. Runs `3D-Speaker CAM++` (`CamPlusSpeakerEmbeddingEngine`) on each active local speaker's
 *    clean (non-overlapping) audio spans and closes its ONNX session immediately.
 * 3. Clusters all embeddings globally via [SpeakerClusteringEngine.cluster] (incremental AHC +
 *    optional [EnrolledVoiceprint] matching).
 * 4. Projects per-window local speakers onto their global speaker IDs and stitches overlapping
 *    windows into a clean, unified [DiarizationSegment] timeline + speech regions for ASR.
 *
 * Total peak memory is ~85 MB and all ONNX sessions are closed before Phase 2 ASR opens.
 */
object NeuralSpeakerDiarizer {
    /** Calibrated cosine similarity threshold for 3D-Speaker CAM++ 192-dim voiceprints. */
    const val CAM_PLUS_CLUSTER_THRESHOLD = 0.55f
    const val MIN_CLEAN_SEED_MS = 800L
    const val MIN_EMBED_SPAN_MS = 320L
    const val MAX_EMBED_AUDIO_MS = 5_000L
    const val GRID_STEP_MS = 20L
    const val MIN_TURN_DURATION_MS = 150L
    const val BRIDGE_GAP_MS = 220L
    const val ASR_REGION_PAD_MS = 150L

    data class DiarizationResult(
        val segments: List<DiarizationSegment>,
        val centroids: Map<String, FloatArray>,
        val matchedProfiles: Map<String, EnrolledVoiceprint>,
        /** Union of active speech intervals (padded & bounded for Phase 2 ASR chunking). */
        val speechRegions: List<Pair<Long, Long>>,
    )

    internal data class WindowSpeakerKey(
        val windowIndex: Int,
        val localSpeaker: Int,
    )

    /**
     * Runs full neural speaker diarization on [wavFile] using the installed [store].
     */
    fun diarize(
        wavFile: File,
        store: SpeakerDiarizationStore,
        enrolledProfiles: List<EnrolledVoiceprint>,
        cancelled: AtomicBoolean,
        maxAsrChunkMs: Long = 24_000L,
        clusterThreshold: Float = CAM_PLUS_CLUSTER_THRESHOLD,
    ): DiarizationResult {
        require(store.isReady()) { "Speaker diarization pack is not installed" }
        if (cancelled.get() || !wavFile.isFile || wavFile.length() <= DictationAudioRecorder.HEADER_BYTES) {
            return DiarizationResult(emptyList(), emptyMap(), emptyMap(), emptyList())
        }
        val totalSamples = (wavFile.length() - DictationAudioRecorder.HEADER_BYTES) / 2L
        val totalDurationMs = (totalSamples * 1000L) / PyannoteSegmentationEngine.SAMPLE_RATE
        if (totalDurationMs <= 0L) {
            return DiarizationResult(emptyList(), emptyMap(), emptyMap(), emptyList())
        }

        // Step 1: Sliding-window neural speaker segmentation (close before opening CAM++)
        val windows = PyannoteSegmentationEngine.open(store.segmentationFile()).use { segEngine ->
            segEngine.segmentWav(wavFile, cancelled)
        }
        if (cancelled.get() || windows.isEmpty()) {
            return DiarizationResult(emptyList(), emptyMap(), emptyMap(), emptyList())
        }

        // Step 2: Extract 192-dim CAM++ voiceprints for each active (window, localSpeaker)
        val keys = ArrayList<WindowSpeakerKey>()
        val embeddingSegments = ArrayList<SpeakerEmbeddingSegment>()

        CamPlusSpeakerEmbeddingEngine.open(store.embeddingFile()).use { embEngine ->
            for (winIdx in windows.indices) {
                if (cancelled.get()) return DiarizationResult(emptyList(), emptyMap(), emptyMap(), emptyList())
                val win = windows[winIdx]
                for (localSpk in 0 until PyannoteSegmentationEngine.NUM_LOCAL_SPEAKERS) {
                    val cleanSpans = win.cleanSpansByLocal[localSpk]
                    val activeSpans = win.activeSpansByLocal[localSpk]
                    val cleanDur = win.cleanDurationMs(localSpk)
                    val activeDur = win.activeDurationMs(localSpk)
                    if (activeDur < MIN_TURN_DURATION_MS) continue

                    val useClean = cleanDur >= MIN_EMBED_SPAN_MS
                    val sourceSpans = if (useClean) cleanSpans else activeSpans
                    val pcm = collectPcmSpans(wavFile, sourceSpans, MAX_EMBED_AUDIO_MS)
                    if (pcm.size < CamPlusSpeakerEmbeddingEngine.MIN_EMBED_SAMPLES) continue

                    val emb = embEngine.extractEmbedding(pcm, cancelled)
                    if (cancelled.get()) return DiarizationResult(emptyList(), emptyMap(), emptyMap(), emptyList())
                    if (emb.isEmpty()) continue

                    val spanStart = sourceSpans.first().first
                    val spanEnd = sourceSpans.last().second.coerceAtLeast(spanStart + 1L)
                    keys.add(WindowSpeakerKey(winIdx, localSpk))
                    embeddingSegments.add(
                        SpeakerEmbeddingSegment(
                            startMs = spanStart,
                            endMs = spanEnd,
                            embedding = emb,
                            isOverlap = !useClean,
                        ),
                    )
                }
            }
        }

        if (cancelled.get()) {
            return DiarizationResult(emptyList(), emptyMap(), emptyMap(), emptyList())
        }

        return clusterAndStitch(
            windows = windows,
            keys = keys,
            embeddingSegments = embeddingSegments,
            enrolledProfiles = enrolledProfiles,
            totalDurationMs = totalDurationMs,
            maxAsrChunkMs = maxAsrChunkMs,
            clusterThreshold = clusterThreshold,
        )
    }

    /**
     * Pure-Kotlin clustering + cross-window timeline stitching extracted for deterministic
     * JVM unit testing without ONNX Runtime.
     */
    internal fun clusterAndStitch(
        windows: List<PyannoteSegmentationEngine.SegmentationWindow>,
        keys: List<WindowSpeakerKey>,
        embeddingSegments: List<SpeakerEmbeddingSegment>,
        enrolledProfiles: List<EnrolledVoiceprint>,
        totalDurationMs: Long,
        maxAsrChunkMs: Long = 24_000L,
        clusterThreshold: Float = CAM_PLUS_CLUSTER_THRESHOLD,
    ): DiarizationResult {
        if (windows.isEmpty() || embeddingSegments.isEmpty() || keys.size != embeddingSegments.size) {
            return DiarizationResult(emptyList(), emptyMap(), emptyMap(), emptyList())
        }

        val clusterResult = SpeakerClusteringEngine.cluster(
            embeddings = embeddingSegments,
            enrolledProfiles = enrolledProfiles,
            minCleanSegmentMs = MIN_CLEAN_SEED_MS,
            clusterSimilarityThreshold = clusterThreshold,
            enrollmentSimilarityThreshold = SpeakerClusteringEngine.DEFAULT_ENROLLMENT_COSINE_THRESHOLD,
        )
        if (clusterResult.centroids.isEmpty()) {
            return DiarizationResult(emptyList(), emptyMap(), emptyMap(), emptyList())
        }

        // Map each (windowIndex, localSpeaker) -> nearest global cluster centroid
        val localToGlobal = HashMap<WindowSpeakerKey, String>(keys.size)
        for (i in keys.indices) {
            val normEmb = SpeakerClusteringEngine.l2Normalize(embeddingSegments[i].embedding)
            val bestSpeaker = clusterResult.centroids.entries
                .maxByOrNull { SpeakerClusteringEngine.dotNormalized(normEmb, it.value) }
                ?.key ?: "speaker_1"
            localToGlobal[keys[i]] = bestSpeaker
        }

        val stitchedSegments = stitchGlobalTimeline(
            windows = windows,
            localToGlobal = localToGlobal,
            totalDurationMs = totalDurationMs,
        )
        val speechRegions = buildAsrSpeechRegions(
            segments = stitchedSegments,
            totalDurationMs = totalDurationMs,
            maxChunkMs = maxAsrChunkMs,
        )

        return DiarizationResult(
            segments = stitchedSegments,
            centroids = clusterResult.centroids,
            matchedProfiles = clusterResult.matchedProfiles,
            speechRegions = speechRegions,
        )
    }

    /**
     * Projects overlapping 10 s / 5 s segmentation windows onto a unified [GRID_STEP_MS] grid,
     * votes per global speaker across overlapping windows, bridges micro-gaps, and drops blips.
     */
    internal fun stitchGlobalTimeline(
        windows: List<PyannoteSegmentationEngine.SegmentationWindow>,
        localToGlobal: Map<WindowSpeakerKey, String>,
        totalDurationMs: Long,
    ): List<DiarizationSegment> {
        if (windows.isEmpty() || localToGlobal.isEmpty() || totalDurationMs <= 0L) return emptyList()

        val speakerIds = localToGlobal.values.distinct().sorted()
        val speakerIndexById = speakerIds.withIndex().associate { it.value to it.index }
        val numGlobal = speakerIds.size
        val numSlots = ((totalDurationMs + GRID_STEP_MS - 1L) / GRID_STEP_MS).toInt().coerceAtLeast(1)

        // Coverage count and per-speaker positive votes for every 20 ms grid slot
        val coverage = IntArray(numSlots)
        val votes = Array(numGlobal) { IntArray(numSlots) }

        for (winIdx in windows.indices) {
            val win = windows[winIdx]
            val localGlobalIdx = IntArray(PyannoteSegmentationEngine.NUM_LOCAL_SPEAKERS) { localSpk ->
                localToGlobal[WindowSpeakerKey(winIdx, localSpk)]?.let { speakerIndexById[it] } ?: -1
            }
            val startSlot = (win.windowStartMs / GRID_STEP_MS).toInt().coerceIn(0, numSlots - 1)
            val endSlot = ((win.validEndMs + GRID_STEP_MS - 1L) / GRID_STEP_MS).toInt().coerceIn(startSlot, numSlots)

            for (slot in startSlot until endSlot) {
                val slotCenterMs = slot * GRID_STEP_MS + GRID_STEP_MS / 2L
                val relMs = (slotCenterMs - win.windowStartMs).coerceAtLeast(0L)
                val frameIdx = (relMs / win.frameDurationMs).toInt()
                    .coerceIn(0, (win.frameMasks.size - 1).coerceAtLeast(0))
                coverage[slot]++
                val mask = if (win.frameMasks.isNotEmpty()) win.frameMasks[frameIdx] else 0
                if (mask == 0) continue
                for (localSpk in 0 until PyannoteSegmentationEngine.NUM_LOCAL_SPEAKERS) {
                    if ((mask and (1 shl localSpk)) != 0) {
                        val gIdx = localGlobalIdx[localSpk]
                        if (gIdx >= 0) votes[gIdx][slot]++
                    }
                }
            }
        }

        val rawSegments = ArrayList<DiarizationSegment>()
        for (gIdx in 0 until numGlobal) {
            val spkId = speakerIds[gIdx]
            val spkVotes = votes[gIdx]
            val perSpeaker = ArrayList<Pair<Long, Long>>()
            var runStart = -1L

            for (slot in 0 until numSlots) {
                val cov = coverage[slot]
                // Active if >= half of covering windows voted for this speaker
                val active = cov > 0 && spkVotes[slot] * 2 >= cov
                val slotStartMs = slot * GRID_STEP_MS
                if (active) {
                    if (runStart < 0L) runStart = slotStartMs
                } else if (runStart >= 0L) {
                    val runEnd = slotStartMs.coerceAtMost(totalDurationMs)
                    perSpeaker.add(runStart to runEnd)
                    runStart = -1L
                }
            }
            if (runStart >= 0L) {
                perSpeaker.add(runStart to totalDurationMs)
            }

            // Bridge short pauses (< BRIDGE_GAP_MS) for the same speaker, then drop < MIN_TURN_DURATION_MS blips
            val bridged = ArrayList<Pair<Long, Long>>()
            for ((s, e) in perSpeaker) {
                if (bridged.isNotEmpty() && s - bridged.last().second <= BRIDGE_GAP_MS) {
                    val prev = bridged.removeAt(bridged.lastIndex)
                    bridged.add(prev.first to maxOf(prev.second, e))
                } else {
                    bridged.add(s to e)
                }
            }
            for ((s, e) in bridged) {
                if (e - s >= MIN_TURN_DURATION_MS) {
                    rawSegments.add(DiarizationSegment(speakerId = spkId, startMs = s, endMs = e))
                }
            }
        }

        return rawSegments.sortedWith(compareBy<DiarizationSegment>({ it.startMs }, { it.endMs }))
    }

    /**
     * Merges diarization speaker segments into padded ASR speech regions (<= [maxChunkMs]),
     * splitting long regions on speaker-change boundaries whenever possible so ASR chunks
     * stay clean and bounded.
     */
    internal fun buildAsrSpeechRegions(
        segments: List<DiarizationSegment>,
        totalDurationMs: Long,
        maxChunkMs: Long = 24_000L,
        padMs: Long = ASR_REGION_PAD_MS,
    ): List<Pair<Long, Long>> {
        if (segments.isEmpty() || totalDurationMs <= 0L) return emptyList()
        val sorted = segments.sortedWith(compareBy<DiarizationSegment>({ it.startMs }, { it.endMs }))

        // First merge intervals separated by <= 650 ms (keeping regions <= maxChunkMs by splitting at segment boundaries)
        val regions = ArrayList<Pair<Long, Long>>()
        var curStart = (sorted[0].startMs - padMs).coerceAtLeast(0L)
        var curEnd = (sorted[0].endMs + padMs).coerceAtMost(totalDurationMs)

        for (i in 1 until sorted.size) {
            val segStart = (sorted[i].startMs - padMs).coerceAtLeast(0L)
            val segEnd = (sorted[i].endMs + padMs).coerceAtMost(totalDurationMs)
            val gap = segStart - curEnd
            val mergedEnd = maxOf(curEnd, segEnd)
            if (gap <= 650L && (mergedEnd - curStart) <= maxChunkMs) {
                curEnd = mergedEnd
            } else {
                regions.add(curStart to curEnd)
                curStart = segStart
                curEnd = segEnd
            }
        }
        regions.add(curStart to curEnd)
        return WavWaveformAndSegmentEngine.splitLongWindows(regions, maxChunkMs)
    }

    /**
     * Builds speaker-pure ASR windows for non-timestamped backends (`tstt`, `Cactus Whistle`)
     * by merging consecutive same-speaker diarization segments within [mergeGapMs], capped at
     * [maxChunkMs].
     */
    internal fun buildSpeakerPureAsrWindows(
        segments: List<DiarizationSegment>,
        totalDurationMs: Long,
        maxChunkMs: Long = 28_000L,
        mergeGapMs: Long = 1_200L,
        padMs: Long = 100L,
    ): List<DiarizationSegment> {
        if (segments.isEmpty() || totalDurationMs <= 0L) return emptyList()
        val sorted = segments.sortedWith(compareBy<DiarizationSegment>({ it.startMs }, { it.endMs }))
        val out = ArrayList<DiarizationSegment>()
        var curSpk = sorted[0].speakerId
        var curStart = (sorted[0].startMs - padMs).coerceAtLeast(0L)
        var curEnd = (sorted[0].endMs + padMs).coerceAtMost(totalDurationMs)

        fun emitBounded(spk: String, start: Long, end: Long) {
            var cursor = start
            while (cursor < end) {
                val chunkEnd = minOf(end, cursor + maxChunkMs)
                if (chunkEnd > cursor) {
                    out.add(DiarizationSegment(speakerId = spk, startMs = cursor, endMs = chunkEnd))
                }
                cursor = chunkEnd
            }
        }

        for (i in 1 until sorted.size) {
            val seg = sorted[i]
            val segStart = (seg.startMs - padMs).coerceAtLeast(0L)
            val segEnd = (seg.endMs + padMs).coerceAtMost(totalDurationMs)
            if (seg.speakerId == curSpk && segStart - curEnd <= mergeGapMs && (segEnd - curStart) <= maxChunkMs) {
                curEnd = maxOf(curEnd, segEnd)
            } else {
                emitBounded(curSpk, curStart, curEnd)
                curSpk = seg.speakerId
                curStart = segStart
                curEnd = segEnd
            }
        }
        emitBounded(curSpk, curStart, curEnd)
        return out
    }

    private fun collectPcmSpans(
        wavFile: File,
        spans: List<Pair<Long, Long>>,
        maxDurationMs: Long,
    ): FloatArray {
        val maxSamples = ((maxDurationMs * PyannoteSegmentationEngine.SAMPLE_RATE) / 1000L).toInt()
        val chunks = ArrayList<FloatArray>(spans.size)
        var total = 0
        for ((s, e) in spans) {
            if (total >= maxSamples) break
            val pcm = WavWaveformAndSegmentEngine.readPcm16RangeAsFloat(wavFile, s, e)
            if (pcm.isEmpty()) continue
            val take = minOf(pcm.size, maxSamples - total)
            chunks.add(if (take == pcm.size) pcm else pcm.copyOf(take))
            total += take
        }
        if (total == 0) return FloatArray(0)
        val merged = FloatArray(total)
        var offset = 0
        for (c in chunks) {
            System.arraycopy(c, 0, merged, offset, c.size)
            offset += c.size
        }
        return merged
    }
}
