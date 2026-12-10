package com.notcherry.lfm3pocket.dictation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-device `3D-Speaker CAM++` (`speech_campplus_sv_zh_en_16k-common_advanced`) ONNX
 * voiceprint embedding extractor running directly on Hanami's bundled
 * `onnxruntime-android:1.23.2` (ADR 0066).
 *
 * Extracts language-agnostic 192-dim L2-normalized acoustic speaker embeddings from
 * 80-bin Kaldi log-mel Fbank features so Polish, English, and multilingual recordings
 * separate accurately by vocal-tract timbre.
 */
class CamPlusSpeakerEmbeddingEngine private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    private val scaleToPcm16: Boolean,
    private val subtractGlobalMean: Boolean,
    val embeddingDim: Int,
) : AutoCloseable {

    companion object {
        const val SAMPLE_RATE = 16_000
        const val MIN_EMBED_SAMPLES = 4_800 // 300 ms minimum speech for stable voiceprint
        const val MAX_SINGLE_PASS_SAMPLES = SAMPLE_RATE * 5 // 5.0 s max single pass
        private const val SLICE_SAMPLES = SAMPLE_RATE * 3 // 3.0 s slices for long clips
        private const val DEFAULT_EMBEDDING_DIM = 192

        fun open(
            modelFile: File,
            numThreads: Int = 2,
        ): CamPlusSpeakerEmbeddingEngine {
            require(modelFile.isFile) { "CAM++ embedding ONNX file not found: ${modelFile.absolutePath}" }
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(numThreads.coerceIn(1, 4))
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            }
            return try {
                val session = env.createSession(modelFile.absolutePath, opts)
                val meta = session.metadata.customMetadata
                val scaleToPcm16 = meta["normalize_samples"]?.trim() == "0"
                val normType = meta["feature_normalize_type"]?.trim().orEmpty()
                val framework = meta["framework"]?.trim().orEmpty()
                val subtractMean = normType.equals("global-mean", ignoreCase = true) ||
                    framework.equals("wespeaker", ignoreCase = true) ||
                    framework.equals("3d-speaker", ignoreCase = true)
                val outDim = meta["output_dim"]?.toIntOrNull()?.takeIf { it > 0 }
                    ?: DEFAULT_EMBEDDING_DIM
                CamPlusSpeakerEmbeddingEngine(env, session, scaleToPcm16, subtractMean, outDim)
            } finally {
                try {
                    opts.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private val inputName: String = session.inputNames.firstOrNull() ?: "x"

    /**
     * Extracts a unit-length (L2-normalized) 192-dim speaker voiceprint embedding from
     * 16 kHz mono PCM floats in `[-1, 1]`. Returns an empty array if [pcm16kMono] is shorter
     * than [MIN_EMBED_SAMPLES] or cancelled.
     *
     * For clips longer than 5.0 s, averages up to three 3.0 s slices (start, middle, end)
     * and L2-normalizes the result to keep intermediate CNN activations bounded on mobile.
     */
    fun extractEmbedding(
        pcm16kMono: FloatArray,
        cancelled: AtomicBoolean = AtomicBoolean(false),
    ): FloatArray {
        if (cancelled.get() || pcm16kMono.size < MIN_EMBED_SAMPLES) return FloatArray(0)
        if (pcm16kMono.size <= MAX_SINGLE_PASS_SAMPLES) {
            return runSingleSlice(pcm16kMono, cancelled)
        }

        val slices = listOf(
            pcm16kMono.copyOfRange(0, SLICE_SAMPLES),
            pcm16kMono.copyOfRange(
                (pcm16kMono.size - SLICE_SAMPLES) / 2,
                (pcm16kMono.size - SLICE_SAMPLES) / 2 + SLICE_SAMPLES,
            ),
            pcm16kMono.copyOfRange(pcm16kMono.size - SLICE_SAMPLES, pcm16kMono.size),
        )
        var acc: FloatArray? = null
        var count = 0
        for (slice in slices) {
            if (cancelled.get()) return FloatArray(0)
            val emb = runSingleSlice(slice, cancelled)
            if (emb.isEmpty()) continue
            val target = acc ?: FloatArray(emb.size).also { acc = it }
            if (target.size == emb.size) {
                for (i in target.indices) target[i] += emb[i]
                count++
            }
        }
        val summed = acc ?: return FloatArray(0)
        return if (count > 0) SpeakerClusteringEngine.l2Normalize(summed) else FloatArray(0)
    }

    private fun runSingleSlice(pcm: FloatArray, cancelled: AtomicBoolean): FloatArray {
        if (cancelled.get()) return FloatArray(0)
        val features = KaldiFbankExtractor.extract(
            pcm16kMono = pcm,
            scaleToPcm16 = scaleToPcm16,
            subtractGlobalMean = subtractGlobalMean,
        )
        if (features.frameCount <= 0 || cancelled.get()) return FloatArray(0)

        val shape = longArrayOf(1L, features.frameCount.toLong(), KaldiFbankExtractor.NUM_MEL_BINS.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(features.data), shape).use { inTensor ->
            session.run(mapOf(inputName to inTensor)).use { res ->
                val outTensor = res[0] as OnnxTensor
                val fb = outTensor.floatBuffer
                val raw = FloatArray(fb.remaining())
                fb.get(raw)
                return SpeakerClusteringEngine.l2Normalize(raw)
            }
        }
    }

    override fun close() {
        try {
            session.close()
        } catch (_: Throwable) {
        }
    }
}
