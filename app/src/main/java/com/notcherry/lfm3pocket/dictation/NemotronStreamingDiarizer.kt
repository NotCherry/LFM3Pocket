package com.notcherry.lfm3pocket.dictation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlin.math.exp

/**
 * On-device **NVIDIA Nemotron-3-Diarization INT8** (Streaming Sortformer) runner executing
 * directly on Hanami's bundled `onnxruntime-android:1.23.2` (zero extra `.so` binaries).
 *
 * Tracks up to **8 simultaneous speakers** in arrival order (`speaker_1..speaker_8`) using
 * a persistent compressed speaker cache (`spkcache[264]` + `fifo[40]`) and consumes the exact
 * same 128-bin 10 ms log-mel frames produced by [StreamingMelExtractor] for live ASR.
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
     * Pure-Kotlin port of Nemotron-3-Diarization's streaming speaker cache (`spkcache` + `fifo`).
     * Maintains arrival-ordered speaker prototypes across arbitrary recording lengths in bounded
     * RAM (`(264 + 40) * 512 * 4` ≈ 622 KB).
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
        var numFifoFrames: Int = 0
            private set

        fun reset() {
            cacheEmbeds.fill(0f)
            cacheProbs.fill(0f)
            fifoEmbeds.fill(0f)
            numCacheFrames = 0
            numFifoFrames = 0
        }

        fun contextLength(): Int = numCacheFrames + numFifoFrames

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
         * Appends [chunkEmbeds] (`numChunkFrames * dim`) to FIFO and, when FIFO exceeds
         * [maxFifo], pops excess frames into `spkcache` and compresses `spkcache` to at most
         * [maxCache] frames by retaining the highest speaker-activity frames per speaker slot.
         */
        fun update(
            chunkEmbeds: FloatArray,
            chunkProbs: FloatArray,
            numChunkFrames: Int,
        ) {
            if (numChunkFrames <= 0) return
            val appendCount = minOf(numChunkFrames, chunkEmbeds.size / dim)
            if (appendCount <= 0) return

            // Ensure FIFO buffer fits numFifoFrames + appendCount
            val newFifoTotal = numFifoFrames + appendCount
            val combinedFifo = FloatArray(newFifoTotal * dim)
            if (numFifoFrames > 0) {
                System.arraycopy(fifoEmbeds, 0, combinedFifo, 0, numFifoFrames * dim)
            }
            System.arraycopy(chunkEmbeds, 0, combinedFifo, numFifoFrames * dim, appendCount * dim)

            if (newFifoTotal <= maxFifo) {
                System.arraycopy(combinedFifo, 0, fifoEmbeds, 0, newFifoTotal * dim)
                numFifoFrames = newFifoTotal
                return
            }

            val popCount = newFifoTotal - maxFifo
            // Merge popped FIFO frames into speaker cache
            val mergedCacheCount = numCacheFrames + popCount
            val mergedEmbeds = FloatArray(mergedCacheCount * dim)
            val mergedProbs = FloatArray(mergedCacheCount * spkCount)
            if (numCacheFrames > 0) {
                System.arraycopy(cacheEmbeds, 0, mergedEmbeds, 0, numCacheFrames * dim)
                System.arraycopy(cacheProbs, 0, mergedProbs, 0, numCacheFrames * spkCount)
            }
            System.arraycopy(combinedFifo, 0, mergedEmbeds, numCacheFrames * dim, popCount * dim)
            val availProbFrames = minOf(popCount, chunkProbs.size / spkCount)
            if (availProbFrames > 0) {
                System.arraycopy(chunkProbs, 0, mergedProbs, numCacheFrames * spkCount, availProbFrames * spkCount)
            }

            if (mergedCacheCount <= maxCache) {
                System.arraycopy(mergedEmbeds, 0, cacheEmbeds, 0, mergedCacheCount * dim)
                System.arraycopy(mergedProbs, 0, cacheProbs, 0, mergedCacheCount * spkCount)
                numCacheFrames = mergedCacheCount
            } else {
                // Compress to maxCache by selecting top frames per speaker budget (deterministic tie-break)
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

            // Keep remaining maxFifo frames in FIFO
            System.arraycopy(combinedFifo, popCount * dim, fifoEmbeds, 0, maxFifo * dim)
            numFifoFrames = maxFifo
        }
    }

    companion object {
        const val ONSET_THRESHOLD = 0.50f
        const val OFFSET_THRESHOLD = 0.35f
        const val FRAME_MS = 10L // 10 ms per output logit frame

        fun open(
            store: VerifiedOnnxPackStore,
            numThreads: Int = 2,
        ): NemotronStreamingDiarizer {
            require(store.isReady()) { "Nemotron-3-Diarization pack is not installed" }
            val modelFile = store.fileFor(NemotronStreamingDiarizerManifest.MODEL.fileName)
            val constFile = store.fileFor(NemotronStreamingDiarizerManifest.CONSTANTS.fileName)
            val constants = parseConstantsNpz(constFile)

            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(numThreads.coerceIn(1, 4))
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            }
            return try {
                val session = env.createSession(modelFile.absolutePath, opts)
                NemotronStreamingDiarizer(env, session, constants)
            } finally {
                try { opts.close() } catch (_: Throwable) {}
            }
        }

        /** Numerically stable logistic sigmoid avoiding `exp` overflow on large positive logits. */
        internal fun stableSigmoid(x: Float): Float {
            val z = exp((-abs(x)).toDouble())
            return if (x >= 0f) (1.0 / (1.0 + z)).toFloat() else (z / (1.0 + z)).toFloat()
        }

        /**
         * Converts `[numFrames, numSpeakers]` probabilities anchored at [startTimeMs] into
         * live [DiarizationSegment]s using hysteresis thresholding (`onset = 0.50`, `offset = 0.35`).
         */
        internal fun probsToSegments(
            probs: FloatArray,
            numFrames: Int,
            numSpeakers: Int,
            startTimeMs: Long,
            frameMs: Long = FRAME_MS,
            onsetThreshold: Float = ONSET_THRESHOLD,
            offsetThreshold: Float = OFFSET_THRESHOLD,
        ): List<DiarizationSegment> {
            if (numFrames <= 0 || numSpeakers <= 0 || probs.size < numFrames * numSpeakers) return emptyList()
            val segments = ArrayList<DiarizationSegment>()
            for (s in 0 until numSpeakers) {
                var active = false
                var segStart = 0L
                for (f in 0 until numFrames) {
                    val p = probs[f * numSpeakers + s]
                    val tMs = startTimeMs + f.toLong() * frameMs
                    if (!active && p >= onsetThreshold) {
                        active = true
                        segStart = tMs
                    } else if (active && p < offsetThreshold) {
                        if (tMs > segStart) {
                            segments.add(DiarizationSegment("speaker_${s + 1}", segStart, tMs))
                        }
                        active = false
                    }
                }
                if (active) {
                    val endMs = startTimeMs + numFrames.toLong() * frameMs
                    if (endMs > segStart) {
                        segments.add(DiarizationSegment("speaker_${s + 1}", segStart, endMs))
                    }
                }
            }
            return segments.sortedWith(compareBy<DiarizationSegment>({ it.startMs }, { it.endMs }))
        }

        /** Pure-Kotlin `.npz` parser reading Nemotron-3-Diarization scalar int64s & `silence_embeds.npy`. */
        internal fun parseConstantsNpz(npzFile: File): Constants {
            if (!npzFile.isFile) return Constants()
            var hidden = 512
            var numSpk = 8
            var sub = 8
            var cacheLen = 264
            var fifoLen = 40
            var period = 300
            var sil = FloatArray(512)

            ZipInputStream(npzFile.inputStream().buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val bytes = zis.readBytes()
                    val payload = extractNpyPayload(bytes) ?: continue
                    val bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
                    when (entry.name) {
                        "hidden_size.npy" -> if (payload.size >= 8) hidden = bb.long.toInt()
                        "num_speakers.npy" -> if (payload.size >= 8) numSpk = bb.long.toInt()
                        "subsampling_factor.npy" -> if (payload.size >= 8) sub = bb.long.toInt()
                        "speaker_cache_length.npy" -> if (payload.size >= 8) cacheLen = bb.long.toInt()
                        "fifo_length.npy" -> if (payload.size >= 8) fifoLen = bb.long.toInt()
                        "speaker_cache_update_period.npy" -> if (payload.size >= 8) period = bb.long.toInt()
                        "silence_embeds.npy" -> {
                            val count = payload.size / 4
                            sil = FloatArray(count) { bb.float }
                        }
                    }
                }
            }
            return Constants(hidden, numSpk, sub, cacheLen, fifoLen, period, sil)
        }

        private fun extractNpyPayload(bytes: ByteArray): ByteArray? {
            if (bytes.size < 10) return null
            if (bytes[0] != 0x93.toByte() || bytes[1] != 'N'.code.toByte()) return null
            val major = bytes[6].toInt() and 0xFF
            val headerLen: Int
            val headerStart: Int
            if (major == 1) {
                headerLen = (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8)
                headerStart = 10
            } else {
                if (bytes.size < 12) return null
                headerLen = ByteBuffer.wrap(bytes, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int
                headerStart = 12
            }
            val dataStart = headerStart + headerLen
            if (dataStart > bytes.size) return null
            return bytes.copyOfRange(dataStart, bytes.size)
        }
    }

    private val cache = SpeakerCacheManager(constants)
    private var processedMelFrames = 0L

    fun reset() {
        cache.reset()
        processedMelFrames = 0L
    }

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

                return probsToSegments(
                    probs = chunkProbs,
                    numFrames = chunkLogitFrames,
                    numSpeakers = numSpk,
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
