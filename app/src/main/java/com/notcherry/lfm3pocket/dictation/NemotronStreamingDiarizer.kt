package com.notcherry.lfm3pocket.dictation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream
import kotlin.math.exp

/**
 * Experimental live-preview runner for **NVIDIA Nemotron-3-Diarization INT8** (Sortformer)
 * executing on Hanami's bundled `onnxruntime-android:1.23.2` (zero extra `.so` binaries).
 *
 * **Provenance & Scope (ADR 0067):** The pinned third-party export
 * (`joosthel/Nemotron-3-Diarization-ONNX`) targets 30.4 s chunks with `preprocessor_core.onnx`.
 * Running it on 560 ms chunks from [StreamingMelExtractor] is an **experimental live-preview
 * heuristic** for real-time speaker labels during recording; archival accuracy & 192-dim voiceprint
 * biometrics are provided by **Studio Refine** (ADR 0066 `pyannote-3.0 + CAM++`).
 *
 * Tracks up to **8 simultaneous speakers** in arrival order (`speaker_1..speaker_8`) using a
 * bounded speaker cache heuristic ([SpeakerCacheManager]) and cross-chunk stateful hysteresis
 * ([StreamingHysteresisDecoder]).
 */
class NemotronStreamingDiarizer private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    private val constants: Constants,
) : AutoCloseable {

    data class Constants(
        val hiddenSize: Int = 512,
        val numSpeakers: Int = 8,
        val subsamplingFactor: Int = 8,
        val speakerCacheLength: Int = 264,
        val fifoLength: Int = 40,
        val speakerCacheUpdatePeriod: Int = 300,
        val silenceEmbeds: FloatArray = FloatArray(512),
    )

    /**
     * Bounded arrival-ordered speaker cache heuristic (`spkcache` + `fifo`) maintaining speaker
     * prototypes across arbitrary recording lengths in bounded RAM (~622 KB).
     *
     * Note: this is a lightweight per-speaker top-K retention heuristic (not a 1:1 port of NeMo's
     * offline log-prob boost / silence-pad compression). FIFO retains both embeddings AND their
     * corresponding per-frame speaker probabilities in lockstep so evicted frames are always
     * ranked by their own activity scores.
     */
    internal class SpeakerCacheManager(
        private val constants: Constants,
    ) {
        private val dim = constants.hiddenSize
        private val spkCount = constants.numSpeakers
        private val maxCache = constants.speakerCacheLength
        private val maxFifo = constants.fifoLength

        private val cacheEmbeds = FloatArray(maxCache * dim)
        private val cacheProbs = FloatArray(maxCache * spkCount)
        var numCacheFrames: Int = 0
            private set

        private val fifoEmbeds = FloatArray((maxFifo + 512) * dim)
        private val fifoProbs = FloatArray((maxFifo + 512) * spkCount)
        var numFifoFrames: Int = 0
            private set

        fun reset() {
            cacheEmbeds.fill(0f)
            cacheProbs.fill(0f)
            fifoEmbeds.fill(0f)
            fifoProbs.fill(0f)
            numCacheFrames = 0
            numFifoFrames = 0
        }

        fun contextLength(): Int = numCacheFrames + numFifoFrames

        /** Snapshot of active cache embeddings `[numCacheFrames * dim]` for unit tests. */
        internal fun cacheEmbedsSnapshot(): FloatArray = cacheEmbeds.copyOf(numCacheFrames * dim)

        /** Snapshot of active cache probabilities `[numCacheFrames * spkCount]` for unit tests. */
        internal fun cacheProbsSnapshot(): FloatArray = cacheProbs.copyOf(numCacheFrames * spkCount)

        /** Concatenates `[spkcache[0..numCacheFrames], fifo[0..numFifoFrames]]` into `[1, L_ctx, D]`. */
        fun buildContextEmbeds(): FloatArray {
            val total = contextLength()
            if (total == 0) return FloatArray(0)
            val out = FloatArray(total * dim)
            if (numCacheFrames > 0) {
                System.arraycopy(cacheEmbeds, 0, out, 0, numCacheFrames * dim)
            }
            if (numFifoFrames > 0) {
                System.arraycopy(fifoEmbeds, 0, out, numCacheFrames * dim, numFifoFrames * dim)
            }
            return out
        }

        /**
         * Appends [chunkEmbeds] and their matching [chunkProbs] to FIFO; when FIFO exceeds
         * [maxFifo], evicts the oldest `popCount` frames WITH THEIR OWN probabilities into
         * `spkcache` and compresses `spkcache` to at most [maxCache] frames.
         */
        fun update(
            chunkEmbeds: FloatArray,
            chunkProbs: FloatArray,
            numChunkFrames: Int,
        ) {
            if (numChunkFrames <= 0) return
            val appendCount = minOf(numChunkFrames, chunkEmbeds.size / dim, chunkProbs.size / spkCount)
            if (appendCount <= 0) return

            val newFifoTotal = numFifoFrames + appendCount
            val combinedFifoEmbeds = FloatArray(newFifoTotal * dim)
            val combinedFifoProbs = FloatArray(newFifoTotal * spkCount)
            if (numFifoFrames > 0) {
                System.arraycopy(fifoEmbeds, 0, combinedFifoEmbeds, 0, numFifoFrames * dim)
                System.arraycopy(fifoProbs, 0, combinedFifoProbs, 0, numFifoFrames * spkCount)
            }
            System.arraycopy(chunkEmbeds, 0, combinedFifoEmbeds, numFifoFrames * dim, appendCount * dim)
            System.arraycopy(chunkProbs, 0, combinedFifoProbs, numFifoFrames * spkCount, appendCount * spkCount)

            if (newFifoTotal <= maxFifo) {
                System.arraycopy(combinedFifoEmbeds, 0, fifoEmbeds, 0, newFifoTotal * dim)
                System.arraycopy(combinedFifoProbs, 0, fifoProbs, 0, newFifoTotal * spkCount)
                numFifoFrames = newFifoTotal
                return
            }

            val popCount = newFifoTotal - maxFifo
            val mergedCacheCount = numCacheFrames + popCount
            val mergedEmbeds = FloatArray(mergedCacheCount * dim)
            val mergedProbs = FloatArray(mergedCacheCount * spkCount)
            if (numCacheFrames > 0) {
                System.arraycopy(cacheEmbeds, 0, mergedEmbeds, 0, numCacheFrames * dim)
                System.arraycopy(cacheProbs, 0, mergedProbs, 0, numCacheFrames * spkCount)
            }
            // Copy oldest popped FIFO embeddings AND their matching probabilities
            System.arraycopy(combinedFifoEmbeds, 0, mergedEmbeds, numCacheFrames * dim, popCount * dim)
            System.arraycopy(combinedFifoProbs, 0, mergedProbs, numCacheFrames * spkCount, popCount * spkCount)

            if (mergedCacheCount <= maxCache) {
                System.arraycopy(mergedEmbeds, 0, cacheEmbeds, 0, mergedCacheCount * dim)
                System.arraycopy(mergedProbs, 0, cacheProbs, 0, mergedCacheCount * spkCount)
                numCacheFrames = mergedCacheCount
            } else {
                // Bounded top-K per-speaker heuristic with deterministic index tie-breaking
                val perSpeakerBudget = (maxCache / spkCount).coerceAtLeast(1)
                val selected = LinkedHashSet<Int>(maxCache)
                for (s in 0 until spkCount) {
                    val ranked = (0 until mergedCacheCount).sortedWith(
                        compareByDescending<Int> { mergedProbs[it * spkCount + s] }.thenBy { it },
                    )
                    var taken = 0
                    for (idx in ranked) {
                        if (selected.size >= maxCache || taken >= perSpeakerBudget) break
                        if (selected.add(idx)) taken++
                    }
                }
                val ordered = selected.sorted()
                var dst = 0
                for (srcIdx in ordered) {
                    System.arraycopy(mergedEmbeds, srcIdx * dim, cacheEmbeds, dst * dim, dim)
                    System.arraycopy(mergedProbs, srcIdx * spkCount, cacheProbs, dst * spkCount, spkCount)
                    dst++
                }
                numCacheFrames = dst
            }

            // Retain newest maxFifo frames and their matching probabilities in FIFO
            System.arraycopy(combinedFifoEmbeds, popCount * dim, fifoEmbeds, 0, maxFifo * dim)
            System.arraycopy(combinedFifoProbs, popCount * spkCount, fifoProbs, 0, maxFifo * spkCount)
            numFifoFrames = maxFifo
        }
    }

    /**
     * Stateful cross-chunk hysteresis decoder (`onset = 0.50`, `offset = 0.35`) so speakers staying
     * in `[0.35, 0.50)` across a 560 ms chunk boundary remain continuously active instead of being
     * dropped or fragmented.
     */
    internal class StreamingHysteresisDecoder(
        private val numSpeakers: Int,
        private val onset: Float = ONSET_THRESHOLD,
        private val offset: Float = OFFSET_THRESHOLD,
        private val minSegmentMs: Long = MIN_SEGMENT_MS,
    ) {
        private val active = BooleanArray(numSpeakers)
        private val segStartMs = LongArray(numSpeakers)

        fun reset() {
            active.fill(false)
            segStartMs.fill(0L)
        }

        /**
         * Processes a chunk of probabilities `[numFrames, numSpeakers]` starting at [startTimeMs]
         * and returns all completed segments plus live snapshots of currently open segments so
         * live captions can attribute words immediately while preserving hysteresis state.
         */
        fun acceptProbs(
            probs: FloatArray,
            numFrames: Int,
            startTimeMs: Long,
        ): List<DiarizationSegment> {
            if (numFrames <= 0) return emptyList()
            val out = ArrayList<DiarizationSegment>()
            val chunkEndMs = startTimeMs + numFrames.toLong() * FRAME_MS

            for (s in 0 until numSpeakers) {
                val spkId = "speaker_${s + 1}"
                for (f in 0 until numFrames) {
                    val p = probs[f * numSpeakers + s]
                    val tMs = startTimeMs + f.toLong() * FRAME_MS
                    if (!active[s] && p >= onset) {
                        active[s] = true
                        segStartMs[s] = tMs
                    } else if (active[s] && p < offset) {
                        if (tMs - segStartMs[s] >= minSegmentMs) {
                            out.add(DiarizationSegment(spkId, segStartMs[s], tMs))
                        }
                        active[s] = false
                    }
                }
                // Emit a live-preview segment for still-active speakers WITHOUT closing hysteresis state
                if (active[s] && chunkEndMs - segStartMs[s] >= minSegmentMs) {
                    out.add(DiarizationSegment(spkId, segStartMs[s], chunkEndMs))
                }
            }
            out.sortWith(compareBy<DiarizationSegment> { it.startMs }.thenBy { it.speakerId })
            return out
        }

        /** Closes any still-active speaker segments at [endTimeMs] (on stop or timeline gap). */
        fun flush(endTimeMs: Long): List<DiarizationSegment> {
            val out = ArrayList<DiarizationSegment>()
            for (s in 0 until numSpeakers) {
                if (active[s]) {
                    if (endTimeMs - segStartMs[s] >= minSegmentMs) {
                        out.add(DiarizationSegment("speaker_${s + 1}", segStartMs[s], endTimeMs))
                    }
                    active[s] = false
                }
            }
            out.sortWith(compareBy<DiarizationSegment> { it.startMs }.thenBy { it.speakerId })
            return out
        }
    }

    companion object {
        const val ONSET_THRESHOLD = 0.50f
        const val OFFSET_THRESHOLD = 0.35f
        const val MIN_SEGMENT_MS = 120L
        const val FRAME_MS = 10L // logits are at 10 ms mel frame resolution

        fun open(
            store: VerifiedOnnxPackStore,
            numThreads: Int = 2,
        ): NemotronStreamingDiarizer {
            require(store.isReady()) { "Nemotron-3 Diarization pack is not installed" }
            val constants = parseConstantsNpzStrict(store.fileFor(NemotronStreamingDiarizerManifest.CONSTANTS.fileName))
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(numThreads.coerceIn(1, 2))
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            }
            val session = try {
                env.createSession(store.fileFor(NemotronStreamingDiarizerManifest.MODEL.fileName).absolutePath, opts)
            } finally {
                try { opts.close() } catch (_: Throwable) {}
            }
            return NemotronStreamingDiarizer(env, session, constants)
        }

        /**
         * Strictly parses `constants.npz` (ZIP of `.npy` v1/v2 arrays). Fails fast with [IOException]
         * if the file is missing, corrupt, has an unsupported dtype, or `silence_embeds.size != hiddenSize`.
         */
        internal fun parseConstantsNpzStrict(npzFile: File): Constants {
            if (!npzFile.isFile) {
                throw IOException("Required Nemotron-3 Diarization constants.npz is missing: ${npzFile.absolutePath}")
            }
            var hiddenSize: Int? = null
            var numSpeakers: Int? = null
            var subsampling: Int? = null
            var cacheLen: Int? = null
            var fifoLen: Int? = null
            var updatePeriod: Int? = null
            var silenceEmbeds: FloatArray? = null

            ZipInputStream(npzFile.inputStream().buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val bytes = zis.readBytes()
                    when (entry.name) {
                        "hidden_size.npy" -> hiddenSize = readNpyScalarIntStrict(bytes, entry.name)
                        "num_speakers.npy" -> numSpeakers = readNpyScalarIntStrict(bytes, entry.name)
                        "subsampling_factor.npy" -> subsampling = readNpyScalarIntStrict(bytes, entry.name)
                        "speaker_cache_length.npy" -> cacheLen = readNpyScalarIntStrict(bytes, entry.name)
                        "fifo_length.npy" -> fifoLen = readNpyScalarIntStrict(bytes, entry.name)
                        "speaker_cache_update_period.npy" -> updatePeriod = readNpyScalarIntStrict(bytes, entry.name)
                        "silence_embeds.npy" -> silenceEmbeds = readNpyFloatArrayStrict(bytes, entry.name)
                    }
                    zis.closeEntry()
                }
            }
            val hs = hiddenSize ?: throw IOException("constants.npz missing hidden_size.npy")
            val ns = numSpeakers ?: throw IOException("constants.npz missing num_speakers.npy")
            val sub = subsampling ?: throw IOException("constants.npz missing subsampling_factor.npy")
            val cl = cacheLen ?: throw IOException("constants.npz missing speaker_cache_length.npy")
            val fl = fifoLen ?: throw IOException("constants.npz missing fifo_length.npy")
            val sil = silenceEmbeds ?: throw IOException("constants.npz missing silence_embeds.npy")
            if (sil.size != hs) {
                throw IOException("constants.npz silence_embeds length (${sil.size}) != hidden_size ($hs)")
            }
            return Constants(
                hiddenSize = hs,
                numSpeakers = ns,
                subsamplingFactor = sub,
                speakerCacheLength = cl,
                fifoLength = fl,
                speakerCacheUpdatePeriod = updatePeriod ?: 300,
                silenceEmbeds = sil,
            )
        }

        private fun npyHeaderAndOffset(bytes: ByteArray, entryName: String): Pair<String, Int> {
            if (bytes.size < 10 || bytes[0] != 0x93.toByte() || bytes[1] != 'N'.code.toByte()) {
                throw IOException("Invalid .npy magic header in $entryName")
            }
            val major = bytes[6].toInt() and 0xFF
            val headerLen = if (major == 1) {
                (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8)
            } else {
                ByteBuffer.wrap(bytes, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int
            }
            val offset = (if (major == 1) 10 else 12) + headerLen
            if (offset > bytes.size) throw IOException("Truncated .npy header in $entryName")
            val header = String(bytes, if (major == 1) 10 else 12, headerLen, Charsets.US_ASCII)
            return header to offset
        }

        private fun readNpyScalarIntStrict(bytes: ByteArray, entryName: String): Int {
            val (header, off) = npyHeaderAndOffset(bytes, entryName)
            val bb = ByteBuffer.wrap(bytes, off, bytes.size - off).order(ByteOrder.LITTLE_ENDIAN)
            return when {
                header.contains("<i8") && bb.remaining() >= 8 -> bb.long.toInt()
                header.contains("<i4") && bb.remaining() >= 4 -> bb.int
                else -> throw IOException("Unsupported scalar int dtype in $entryName: $header")
            }
        }

        private fun readNpyFloatArrayStrict(bytes: ByteArray, entryName: String): FloatArray {
            val (header, off) = npyHeaderAndOffset(bytes, entryName)
            val rem = bytes.size - off
            val bb = ByteBuffer.wrap(bytes, off, rem).order(ByteOrder.LITTLE_ENDIAN)
            return when {
                header.contains("<f4") -> {
                    val count = rem / 4
                    FloatArray(count) { bb.float }
                }
                header.contains("<f8") -> {
                    val count = rem / 8
                    FloatArray(count) { bb.double.toFloat() }
                }
                else -> throw IOException("Unsupported float array dtype in $entryName: $header")
            }
        }

        internal fun probsToSegments(
            probs: FloatArray,
            numFrames: Int,
            numSpeakers: Int,
            startTimeMs: Long,
        ): List<DiarizationSegment> =
            StreamingHysteresisDecoder(numSpeakers).acceptProbs(probs, numFrames, startTimeMs)

        private fun stableSigmoid(x: Float): Float =
            if (x >= 0f) {
                (1.0 / (1.0 + exp(-x.toDouble()))).toFloat()
            } else {
                val e = exp(x.toDouble())
                (e / (1.0 + e)).toFloat()
            }
    }

    private val cache = SpeakerCacheManager(constants)
    private val hysteresis = StreamingHysteresisDecoder(constants.numSpeakers)
    private var processedMelFrames = 0L

    fun reset() {
        cache.reset()
        hysteresis.reset()
        processedMelFrames = 0L
    }

    /**
     * Advances the diarizer's timeline clock without running ONNX inference (used during
     * `THROTTLED` mode or ring-buffer drops) so subsequent speaker segments stay aligned with ASR.
     */
    fun skipFrames(melFrameCount: Int): List<DiarizationSegment> {
        if (melFrameCount <= 0) return emptyList()
        val closed = hysteresis.flush(processedMelFrames * FRAME_MS)
        processedMelFrames += melFrameCount.toLong()
        return closed
    }

    /** Closes any active speaker segments at the current timeline cursor. */
    fun flush(): List<DiarizationSegment> =
        hysteresis.flush(processedMelFrames * FRAME_MS)

    /**
     * Runs one streaming diarization step on [melChunk] (`[frameCount, 128]`), updates the
     * arrival-ordered 8-speaker cache, and returns live [DiarizationSegment]s for this step.
     */
    fun acceptMelChunk(
        melChunk: StreamingMelExtractor.MelChunk,
        cancelled: AtomicBoolean = AtomicBoolean(false),
    ): List<DiarizationSegment> {
        if (cancelled.get() || melChunk.frameCount <= 0) return emptyList()
        val ctxLen = cache.contextLength()
        val ctxEmbeds = cache.buildContextEmbeds()
        val startTimeMs = processedMelFrames * FRAME_MS

        val inputs = LinkedHashMap<String, OnnxTensor>()
        try {
            inputs["chunk_mel"] = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(melChunk.frameMajor),
                longArrayOf(1L, melChunk.frameCount.toLong(), StreamingMelExtractor.NUM_MEL_BINS.toLong()),
            )
            inputs["chunk_mel_length"] = OnnxTensor.createTensor(
                env,
                LongBuffer.wrap(longArrayOf(melChunk.frameCount.toLong())),
                longArrayOf(),
            )
            inputs["context_embeds"] = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(ctxEmbeds),
                longArrayOf(1L, ctxLen.toLong(), constants.hiddenSize.toLong()),
            )
            inputs["context_length"] = OnnxTensor.createTensor(
                env,
                LongBuffer.wrap(longArrayOf(ctxLen.toLong())),
                longArrayOf(),
            )

            session.run(inputs).use { res ->
                val logitsTensor = res[0] as OnnxTensor
                val embTensor = res[1] as OnnxTensor
                val totalLogitFrames = logitsTensor.info.shape[1].toInt()
                val numSpk = logitsTensor.info.shape[2].toInt()
                val numChunkEmbFrames = embTensor.info.shape[1].toInt()

                val allLogits = FloatArray(logitsTensor.floatBuffer.remaining()).also { logitsTensor.floatBuffer.get(it) }
                val chunkEmbeds = FloatArray(embTensor.floatBuffer.remaining()).also { embTensor.floatBuffer.get(it) }

                val chunkLogitStart = (ctxLen * constants.subsamplingFactor).coerceIn(0, totalLogitFrames)
                val chunkLogitFrames = (totalLogitFrames - chunkLogitStart).coerceAtLeast(0)
                val chunkProbs = FloatArray(chunkLogitFrames * numSpk)
                for (i in 0 until chunkLogitFrames * numSpk) {
                    chunkProbs[i] = stableSigmoid(allLogits[chunkLogitStart * numSpk + i])
                }

                // Pool per-embed-frame probs for speaker cache update
                val pooledProbs = FloatArray(numChunkEmbFrames * numSpk)
                val sub = constants.subsamplingFactor.coerceAtLeast(1)
                for (ef in 0 until numChunkEmbFrames) {
                    val fStart = ef * sub
                    val fEnd = minOf(chunkLogitFrames, fStart + sub)
                    val cnt = (fEnd - fStart).coerceAtLeast(1)
                    for (s in 0 until numSpk) {
                        var sum = 0f
                        for (f in fStart until fEnd) sum += chunkProbs[f * numSpk + s]
                        pooledProbs[ef * numSpk + s] = sum / cnt
                    }
                }
                cache.update(chunkEmbeds, pooledProbs, numChunkEmbFrames)
                processedMelFrames += melChunk.frameCount

                return hysteresis.acceptProbs(
                    probs = chunkProbs,
                    numFrames = chunkLogitFrames,
                    startTimeMs = startTimeMs,
                )
            }
        } finally {
            inputs.values.forEach { t -> try { t.close() } catch (_: Throwable) {} }
        }
    }

    override fun close() {
        try { session.close() } catch (_: Throwable) {}
    }
}
