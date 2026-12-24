package com.notcherry.lfm3pocket.dictation

import android.app.ActivityManager
import android.content.Context
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

/**
 * End-to-end on-device neural speaker diarization orchestrator (ADR 0066):
 *
 * 1. Runs `pyannote-segmentation-3.0` (`PyannoteSegmentationEngine`) in 10 s / 5 s sliding
 *    windows and closes its ONNX session immediately.
 * 2. Runs `3D-Speaker CAM++` (`CamPlusSpeakerEmbeddingEngine`) on each active local speaker's
 *    clean (non-overlapping) audio spans and closes its ONNX session immediately.
 * 3. Clusters embeddings globally via [SpeakerClusteringEngine.cluster] (bounded to
 *    [MAX_AHC_SEEDS] evenly-spaced clean seeds so 1–3 h recordings stay in < 400 KB AHC RAM
 *    and O(N·K) assignment time) plus optional [EnrolledVoiceprint] matching.
 * 4. Projects per-window local speakers onto their global speaker IDs with center-weighted,
 *    deduplicated voting across overlapping windows into a unified [DiarizationSegment] timeline
 *    and strictly disjoint speech regions for Phase 2 ASR.
 */
object NeuralSpeakerDiarizer {
    /** Initial calibrated cosine similarity threshold for 3D-Speaker CAM++ 192-dim voiceprints. */
    const val CAM_PLUS_CLUSTER_THRESHOLD = 0.55f
    const val MIN_CLEAN_SEED_MS = 800L
    const val MIN_EMBED_SPAN_MS = 320L
    const val MAX_EMBED_AUDIO_MS = 5_000L
    /** Caps AHC O(n^2) similarity matrix to <= 300x300 (~360 KB) even on 2–3 hour recordings. */
    const val MAX_AHC_SEEDS = 300
    const val GRID_STEP_MS = 20L
    const val MIN_TURN_DURATION_MS = 150L
    const val BRIDGE_GAP_MS = 220L
    const val ASR_REGION_PAD_MS = 150L
    const val MIN_REQUIRED_AVAIL_MB = 600L

    sealed interface PreflightResult {
        data object Ok : PreflightResult
        data class LowMemory(val availMb: Long, val requiredMb: Long) : PreflightResult
    }

    /** Pure-Kotlin memory headroom check extracted for deterministic JVM unit tests. */
    internal fun evaluateMemoryHeadroom(
        availMb: Long,
        lowMemory: Boolean,
        requiredMb: Long = MIN_REQUIRED_AVAIL_MB,
    ): PreflightResult = if (lowMemory || availMb < requiredMb) {
        PreflightResult.LowMemory(availMb = availMb.coerceAtLeast(0L), requiredMb = requiredMb)
    } else {
        PreflightResult.Ok
    }

    /** Checks available device RAM before loading pyannote + CAM++ ONNX sessions. */
    fun preflightCheck(
        context: Context?,
        requiredMb: Long = MIN_REQUIRED_AVAIL_MB,
    ): PreflightResult {
        val am = context?.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return PreflightResult.Ok
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val availMb = memInfo.availMem / (1024L * 1024L)
        return evaluateMemoryHeadroom(availMb = availMb, lowMemory = memInfo.lowMemory, requiredMb = requiredMb)
    }

    data class DiarizationResult(
        val segments: List<DiarizationSegment>,
        val centroids: Map<String, FloatArray>,
        val matchedProfiles: Map<String, EnrolledVoiceprint>,
        /** Strictly disjoint, bounded union of active speech intervals for Phase 2 ASR. */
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
        context: Context? = null,
        maxAsrChunkMs: Long = 24_000L,
        clusterThreshold: Float = CAM_PLUS_CLUSTER_THRESHOLD,
    ): DiarizationResult {
        require(store.isReady()) { "Speaker diarization pack is not installed" }
        if (context != null) {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val memInfo = ActivityManager.MemoryInfo()
                am.getMemoryInfo(memInfo)
                if (memInfo.lowMemory) {
                    throw IOException("Device memory is too low to run neural speaker diarization")
                }
            }
        }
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
                    val rawPcm = collectPcmSpans(wavFile, sourceSpans, MAX_EMBED_AUDIO_MS)
                    if (rawPcm.size < CamPlusSpeakerEmbeddingEngine.MIN_EMBED_SAMPLES) continue

                    val emb = embEngine.extractEmbedding(rawPcm, cancelled)
                    if (cancelled.get()) return DiarizationResult(emptyList(), emptyMap(), emptyMap(), emptyList())
                    if (emb.isEmpty()) continue

                    val spanStart = sourceSpans.first().first
                    val spanEnd = sourceSpans.last().second.coerceAtLeast(spanStart + 1L)
                    // Use actual audio duration fed into CAM++ (excluding silence gaps between spans)
                    val effectiveMs = (rawPcm.size.toLong() * 1000L) / PyannoteSegmentationEngine.SAMPLE_RATE
                    keys.add(WindowSpeakerKey(winIdx, localSpk))
                    embeddingSegments.add(
                        SpeakerEmbeddingSegment(
                            startMs = spanStart,
                            endMs = spanEnd,
                            embedding = emb,
                            isOverlap = !useClean,
                            effectiveDurationMs = effectiveMs,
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
        maxAhcSeeds: Int = MAX_AHC_SEEDS,
    ): DiarizationResult {
        if (windows.isEmpty() || embeddingSegments.isEmpty() || keys.size != embeddingSegments.size) {
            return DiarizationResult(emptyList(), emptyMap(), emptyMap(), emptyList())
        }

        // Bound AHC seed count via deterministic stratified sub-sampling across time so
        // 1–3 hour recordings stay O(MAX_AHC_SEEDS^2) RAM (~360 KB) and fast on mobile.
        val cleanIndices = embeddingSegments.indices.filter { idx ->
            val seg = embeddingSegments[idx]
            !seg.isOverlap && seg.effectiveDurationMs >= MIN_CLEAN_SEED_MS && seg.embedding.isNotEmpty()
        }
        val seedSourceIndices = if (cleanIndices.isNotEmpty()) {
            cleanIndices
        } else {
            embeddingSegments.indices.filter { embeddingSegments[it].embedding.isNotEmpty() }
        }
        if (seedSourceIndices.isEmpty()) {
            return DiarizationResult(emptyList(), emptyMap(), emptyMap(), emptyList())
        }

        val cappedSeedEmbeddings = if (seedSourceIndices.size > maxAhcSeeds) {
            val step = seedSourceIndices.size.toDouble() / maxAhcSeeds.toDouble()
            List(maxAhcSeeds) { k ->
                val srcIdx = seedSourceIndices[(k * step).toInt().coerceIn(0, seedSourceIndices.lastIndex)]
                embeddingSegments[srcIdx]
            }
        } else {
            seedSourceIndices.map { embeddingSegments[it] }
        }

        val clusterResult = SpeakerClusteringEngine.cluster(
            embeddings = cappedSeedEmbeddings,
            enrolledProfiles = enrolledProfiles,
            minCleanSegmentMs = MIN_CLEAN_SEED_MS,
            clusterSimilarityThreshold = clusterThreshold,
            enrollmentSimilarityThreshold = SpeakerClusteringEngine.DEFAULT_ENROLLMENT_COSINE_THRESHOLD,
        )
        if (clusterResult.centroids.isEmpty()) {
            return DiarizationResult(emptyList(), emptyMap(), emptyMap(), emptyList())
        }

        // Assign ALL window embeddings to their nearest discovered global centroid in O(N * K),
        // and refine global centroids over all assigned clean embeddings.
        val localToGlobal = HashMap<WindowSpeakerKey, String>(keys.size)
        val centroidSums = LinkedHashMap<String, FloatArray>()
        for (i in keys.indices) {
            val seg = embeddingSegments[i]
            val normEmb = SpeakerClusteringEngine.l2Normalize(seg.embedding)
            val bestSpeaker = clusterResult.centroids.entries
                .maxByOrNull { SpeakerClusteringEngine.dotNormalized(normEmb, it.value) }
                ?.key ?: "speaker_1"
            localToGlobal[keys[i]] = bestSpeaker
            if (!seg.isOverlap && seg.effectiveDurationMs >= MIN_CLEAN_SEED_MS && normEmb.isNotEmpty()) {
                val acc = centroidSums.getOrPut(bestSpeaker) { FloatArray(normEmb.size) }
                if (acc.size == normEmb.size) {
                    for (d in acc.indices) acc[d] += normEmb[d]
                }
            }
        }

        val refinedCentroids = LinkedHashMap<String, FloatArray>(clusterResult.centroids.size)
        for ((spkId, seedCentroid) in clusterResult.centroids) {
            val acc = centroidSums[spkId]
            refinedCentroids[spkId] = if (acc != null) SpeakerClusteringEngine.l2Normalize(acc) else seedCentroid
        }
        val matchedProfiles = SpeakerClusteringEngine.matchEnrolledProfiles(
            centroids = refinedCentroids,
            enrolled = enrolledProfiles,
            threshold = SpeakerClusteringEngine.DEFAULT_ENROLLMENT_COSINE_THRESHOLD,
        )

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
            centroids = refinedCentroids,
            matchedProfiles = matchedProfiles,
            speechRegions = speechRegions,
        )
    }

    /**
     * Projects overlapping 10 s / 5 s segmentation windows onto a unified [GRID_STEP_MS] grid
     * using center-weighted (sine-tapered) voting per window (similar to pyannote's
     * `Inference.aggregate`). Deduplicates votes per window per global speaker and uses strict
     * `> 0.5` weighted majority so 2-window disagreements break cleanly toward the center-most
     * window without creating synthetic overlaps.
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

        val totalWeight = FloatArray(numSlots)
        val weightedVotes = Array(numGlobal) { FloatArray(numSlots) }
        val seenInSlot = IntArray(numGlobal) { -1 }
        var visitToken = 0

        for (winIdx in windows.indices) {
            val win = windows[winIdx]
            val localGlobalIdx = IntArray(PyannoteSegmentationEngine.NUM_LOCAL_SPEAKERS) { localSpk ->
                localToGlobal[WindowSpeakerKey(winIdx, localSpk)]?.let { speakerIndexById[it] } ?: -1
            }
            val startSlot = (win.windowStartMs / GRID_STEP_MS).toInt().coerceIn(0, numSlots - 1)
            val endSlot = ((win.validEndMs + GRID_STEP_MS - 1L) / GRID_STEP_MS).toInt().coerceIn(startSlot, numSlots)
            val winSpanMs = (win.validEndMs - win.windowStartMs).coerceAtLeast(1L).toDouble()

            for (slot in startSlot until endSlot) {
                val slotCenterMs = slot * GRID_STEP_MS + GRID_STEP_MS / 2L
                val relMs = (slotCenterMs - win.windowStartMs).toDouble()
                val frameIdx = ((relMs - win.frameCenterOffsetMs) / win.frameDurationMs).toInt()
                    .coerceIn(0, (win.frameMasks.size - 1).coerceAtLeast(0))

                // Sine-tapered center weight in [0.1, 1.0]: window interior outweighs edges
                val posRatio = (relMs / winSpanMs).coerceIn(0.0, 1.0)
                val w = (0.1 + 0.9 * sin(PI * posRatio)).toFloat()
                totalWeight[slot] += w

                val mask = if (win.frameMasks.isNotEmpty()) win.frameMasks[frameIdx] else 0
                if (mask == 0) continue

                visitToken++
                for (localSpk in 0 until PyannoteSegmentationEngine.NUM_LOCAL_SPEAKERS) {
                    if ((mask and (1 shl localSpk)) != 0) {
                        val gIdx = localGlobalIdx[localSpk]
                        // Count at most one vote per window per global speaker
                        if (gIdx >= 0 && seenInSlot[gIdx] != visitToken) {
                            seenInSlot[gIdx] = visitToken
                            weightedVotes[gIdx][slot] += w
                        }
                    }
                }
            }
        }

        val rawSegments = ArrayList<DiarizationSegment>()
        for (gIdx in 0 until numGlobal) {
            val spkId = speakerIds[gIdx]
            val spkWeights = weightedVotes[gIdx]
            val perSpeaker = ArrayList<Pair<Long, Long>>()
            var runStart = -1L

            for (slot in 0 until numSlots) {
                val tw = totalWeight[slot]
                // Strict > 0.5 majority prevents synthetic overlaps on 2-window boundary disagreement
                val active = tw > 0f && spkWeights[slot] > tw * 0.5f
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
     * Merges diarization speaker segments into **strictly disjoint** padded ASR speech regions
     * (<= [maxChunkMs]) so no boundary audio is ever transcribed twice.
     */
    internal fun buildAsrSpeechRegions(
        segments: List<DiarizationSegment>,
        totalDurationMs: Long,
        maxChunkMs: Long = 24_000L,
        padMs: Long = ASR_REGION_PAD_MS,
    ): List<Pair<Long, Long>> {
        if (segments.isEmpty() || totalDurationMs <= 0L) return emptyList()
        val padded = segments.map { seg ->
            (seg.startMs - padMs).coerceAtLeast(0L) to (seg.endMs + padMs).coerceAtMost(totalDurationMs)
        }
        return mergeAndSplitDisjointRegions(padded, totalDurationMs, maxChunkMs)
    }

    /**
     * Computes the **strictly disjoint** union `pyannoteRegions ∪ vadRegions` bounded to
     * [maxChunkMs] so quiet or short speech missed by Pyannote is still sent to ASR.
     */
    internal fun mergeSpeechRegions(
        pyannoteRegions: List<Pair<Long, Long>>,
        vadRegions: List<Pair<Long, Long>>,
        totalDurationMs: Long,
        maxChunkMs: Long = 24_000L,
    ): List<Pair<Long, Long>> {
        if (totalDurationMs <= 0L) return emptyList()
        val combined = ArrayList<Pair<Long, Long>>(pyannoteRegions.size + vadRegions.size)
        combined.addAll(pyannoteRegions)
        combined.addAll(vadRegions)
        if (combined.isEmpty()) return emptyList()
        return mergeAndSplitDisjointRegions(combined, totalDurationMs, maxChunkMs)
    }

    private fun mergeAndSplitDisjointRegions(
        rawRegions: List<Pair<Long, Long>>,
        totalDurationMs: Long,
        maxChunkMs: Long,
    ): List<Pair<Long, Long>> {
        val sorted = rawRegions
            .map { (s, e) -> s.coerceIn(0L, totalDurationMs) to e.coerceIn(0L, totalDurationMs) }
            .filter { (s, e) -> e > s }
            .sortedWith(compareBy<Pair<Long, Long>>({ it.first }, { it.second }))
        if (sorted.isEmpty()) return emptyList()

        // First collapse all overlapping / touching / <= 650 ms gap intervals into strictly disjoint spans
        val merged = ArrayList<Pair<Long, Long>>()
        var curStart = sorted[0].first
        var curEnd = sorted[0].second
        for (i in 1 until sorted.size) {
            val (s, e) = sorted[i]
            if (s <= curEnd + 650L) {
                curEnd = maxOf(curEnd, e)
            } else {
                merged.add(curStart to curEnd)
                curStart = s
                curEnd = e
            }
        }
        merged.add(curStart to curEnd)

        // Split any disjoint span longer than maxChunkMs at exact non-overlapping boundaries
        return WavWaveformAndSegmentEngine.splitLongWindows(merged, maxChunkMs)
    }

    /**
     * Builds **strictly disjoint** speaker-pure ASR windows for non-timestamped backends
     * (`tstt`, `Cactus Whistle`):
     * 1. Resolves overlapping speaker segments onto a single-speaker disjoint timeline
     *    (assigning overlapped intervals to the dominant/longest segment) so no speech is
     *    ever transcribed twice.
     * 2. Merges consecutive same-speaker spans within [mergeGapMs] (up to [maxChunkMs]).
     * 3. Clamps padding strictly to half the silence gap between adjacent windows so
     *    `windows[i].endMs <= windows[i + 1].startMs` always holds.
     */
    internal fun buildSpeakerPureAsrWindows(
        segments: List<DiarizationSegment>,
        totalDurationMs: Long,
        maxChunkMs: Long = 28_000L,
        mergeGapMs: Long = 1_200L,
        padMs: Long = 100L,
    ): List<DiarizationSegment> {
        if (segments.isEmpty() || totalDurationMs <= 0L) return emptyList()

        // Step 1: Resolve overlaps onto a strictly disjoint single-speaker timeline using sweep points
        val boundaries = sortedSetOf<Long>()
        for (seg in segments) {
            val s = seg.startMs.coerceIn(0L, totalDurationMs)
            val e = seg.endMs.coerceIn(s, totalDurationMs)
            if (e > s) {
                boundaries.add(s)
                boundaries.add(e)
            }
        }
        val pts = boundaries.toLongArray()
        if (pts.size < 2) return emptyList()

        val disjoint = ArrayList<DiarizationSegment>()
        for (i in 0 until pts.size - 1) {
            val a = pts[i]
            val b = pts[i + 1]
            if (b <= a) continue
            // Pick dominant active speaker for [a, b] by longest total segment duration, then earliest start
            val winner = segments
                .filter { it.startMs <= a && it.endMs >= b }
                .maxWithOrNull(
                    compareBy<DiarizationSegment> { it.durationMs }
                        .thenByDescending { -it.startMs }
                        .thenByDescending { it.speakerId },
                ) ?: continue
            if (disjoint.isNotEmpty() && disjoint.last().speakerId == winner.speakerId && disjoint.last().endMs == a) {
                val prev = disjoint.removeAt(disjoint.lastIndex)
                disjoint.add(prev.copy(endMs = b))
            } else {
                disjoint.add(DiarizationSegment(winner.speakerId, a, b))
            }
        }
        if (disjoint.isEmpty()) return emptyList()

        // Step 2: Merge consecutive same-speaker disjoint segments within mergeGapMs (bounded to maxChunkMs)
        val merged = ArrayList<DiarizationSegment>()
        var cur = disjoint[0]
        for (i in 1 until disjoint.size) {
            val next = disjoint[i]
            if (next.speakerId == cur.speakerId &&
                next.startMs - cur.endMs <= mergeGapMs &&
                next.endMs - cur.startMs <= maxChunkMs
            ) {
                cur = cur.copy(endMs = next.endMs)
            } else {
                merged.add(cur)
                cur = next
            }
        }
        merged.add(cur)

        // Step 3: Apply gap-safe padding (clamped to half the gap so adjacent windows NEVER overlap)
        val out = ArrayList<DiarizationSegment>(merged.size)
        for (i in merged.indices) {
            val seg = merged[i]
            val leftGap = if (i == 0) seg.startMs else (seg.startMs - merged[i - 1].endMs).coerceAtLeast(0L)
            val rightGap = if (i == merged.lastIndex) {
                (totalDurationMs - seg.endMs).coerceAtLeast(0L)
            } else {
                (merged[i + 1].startMs - seg.endMs).coerceAtLeast(0L)
            }
            val leftPad = if (i == 0) minOf(padMs, leftGap) else minOf(padMs, leftGap / 2L)
            val rightPad = if (i == merged.lastIndex) minOf(padMs, rightGap) else minOf(padMs, rightGap / 2L)
            val paddedStart = (seg.startMs - leftPad).coerceAtLeast(0L)
            val paddedEnd = (seg.endMs + rightPad).coerceAtMost(totalDurationMs)

            var cursor = paddedStart
            while (cursor < paddedEnd) {
                val chunkEnd = minOf(paddedEnd, cursor + maxChunkMs)
                if (chunkEnd > cursor) {
                    out.add(DiarizationSegment(seg.speakerId, cursor, chunkEnd))
                }
                cursor = chunkEnd
            }
        }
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
