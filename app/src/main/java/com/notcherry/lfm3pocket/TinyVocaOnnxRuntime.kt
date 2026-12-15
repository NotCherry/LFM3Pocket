package com.notcherry.lfm3pocket

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.ArrayList

/** ONNX Runtime synthesis for tiny-voca (Apache-2.0 weights). */
class TinyVocaOnnxRuntime private constructor(
    private val session: OrtSession,
    private val maxTokens: Int,
    private val sampleRate: Int,
) : AutoCloseable {

    fun interface SpeechCancellation {
        fun isCancelled(): Boolean
    }

    fun sampleRateHz(): Int = sampleRate

    @Throws(Exception::class)
    fun synthesizePcm16(text: String, voice: String?): ByteArray =
        synthesizePcm16(text, voice, null)

    @Throws(Exception::class)
    fun synthesizePcm16(text: String, voice: String?, cancellation: SpeechCancellation?): ByteArray {
        checkNotCancelled(cancellation)
        val sentences = TinyVocaSentenceSplit.sentences(TinyVocaSentenceSplit.finished(text))
        val chunks = ArrayList<FloatArray>()
        val budget = maxOf(32, maxTokens - 12)
        // Java "M2".equalsIgnoreCase(voice) is false for a null voice;
        // Kotlin's equals(other, ignoreCase) keeps that semantics.
        val voiceIndex = if ("M2".equals(voice, ignoreCase = true)) 1 else 0
        for (sentence in sentences) {
            checkNotCancelled(cancellation)
            val pieces = TinyVocaSentenceSplit.shrinkForTokens(sentence, budget)
            for (piece in pieces) {
                checkNotCancelled(cancellation)
                val phones = TinyVocaPhonemizerBridge.phonemize(piece)
                if (phones == null || phones.ids.isEmpty()) continue
                val audio = runSession(phones, voiceIndex)
                if (audio.isNotEmpty()) chunks.add(limitPeak(audio))
            }
        }
        if (chunks.isEmpty()) {
            throw IllegalStateException("Nothing speakable in English for tiny-voca")
        }
        var length = 0
        for (chunk in chunks) length += chunk.size
        val merged = FloatArray(length)
        var offset = 0
        for (chunk in chunks) {
            System.arraycopy(chunk, 0, merged, offset, chunk.size)
            offset += chunk.size
        }
        limitPeak(merged)
        return floatToPcm16(merged)
    }

    // Nested `use` mirrors the Java try-with-resources: resources close in
    // reverse acquisition order, with close failures suppressed onto any
    // in-flight exception.
    @Suppress("NestedBlockDepth") // Mechanical conversion; preserves Java resource order.
    @Throws(Exception::class)
    private fun runSession(phones: TinyVocaPhonemes, voiceIndex: Int): FloatArray {
        val count = phones.ids.size.toLong()
        OnnxTensor.createTensor(
            environment(),
            LongBuffer.wrap(phones.ids),
            longArrayOf(1, count),
        ).use { tokens ->
            OnnxTensor.createTensor(
                environment(),
                LongBuffer.wrap(phones.stress),
                longArrayOf(1, count),
            ).use { stress ->
                OnnxTensor.createTensor(
                    environment(),
                    LongBuffer.wrap(longArrayOf(voiceIndex.toLong())),
                    longArrayOf(1),
                ).use { voice ->
                    OnnxTensor.createTensor(
                        environment(),
                        FloatBuffer.wrap(floatArrayOf(1f)),
                        longArrayOf(1),
                    ).use { speed ->
                        OnnxTensor.createTensor(
                            environment(),
                            FloatBuffer.wrap(floatArrayOf(0f)),
                            longArrayOf(1),
                        ).use { pitchShift ->
                            OnnxTensor.createTensor(
                                environment(),
                                FloatBuffer.wrap(floatArrayOf(1f)),
                                longArrayOf(1),
                            ).use { pitchRange ->
                                session.run(
                                    java.util.Map.of<String, OnnxTensor>(
                                        "tokens", tokens,
                                        "stress", stress,
                                        "voice", voice,
                                        "speed", speed,
                                        "pitch_shift", pitchShift,
                                        "pitch_range", pitchRange,
                                    ),
                                ).use { result ->
                                    val value = result.get(0).value
                                    if (value is FloatArray) return value
                                    if (value is Array<*> && value.isArrayOf<FloatArray>()) {
                                        // Java returned ((float[][]) value)[0], which
                                        // is null for a null first row; the caller
                                        // then dereferenced it. Keep an NPE there.
                                        val first = value[0]
                                        if (first is FloatArray) return first
                                        throw NullPointerException()
                                    }
                                    throw IllegalStateException("Unexpected ONNX audio output")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    override fun close() {
        try {
            session.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        @Volatile
        private var env: OrtEnvironment? = null

        @JvmStatic
        @Throws(Exception::class)
        fun open(context: Context?): TinyVocaOnnxRuntime {
            val store = TinyVocaPackStore(requireNotNull(context))
            if (!store.isReady()) {
                throw IllegalStateException("tiny-voca pack is not installed")
            }
            if (!TinyVocaPhonemizerBridge.ensureLoaded(store.phonemizerDir())) {
                throw IllegalStateException("English phonemizer is unavailable on this build")
            }
            val config = store.readConfig()
            val modelConfig = config.optJSONObject("model")
            val maxTokens = if (modelConfig == null) 512 else modelConfig.optInt("max_tokens", 512)
            val sampleRate = config.optInt("sample_rate", 24000)
            val environment = environment()
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(CpuTopology.recommendedDecodeThreads())
                val session = environment.createSession(store.onnxModel().absolutePath, options)
                return TinyVocaOnnxRuntime(session, maxTokens, sampleRate)
            }
        }

        // Package-private in Java. @JvmName keeps the exact JVM name:
        // internal members are otherwise name-mangled, which would break
        // the Java test caller.
        @JvmStatic
        @JvmName("checkNotCancelled")
        @Throws(SpeechSynthesisCancelled::class)
        internal fun checkNotCancelled(cancellation: SpeechCancellation?) {
            if (cancellation != null && cancellation.isCancelled()) {
                throw SpeechSynthesisCancelled()
            }
        }

        private fun limitPeak(samples: FloatArray): FloatArray {
            var loudest = 0f
            for (sample in samples) loudest = maxOf(loudest, Math.abs(sample))
            if (loudest > 0.99f) {
                val scale = 0.99f / loudest
                for (i in samples.indices) samples[i] *= scale
            }
            return samples
        }

        private fun floatToPcm16(samples: FloatArray): ByteArray {
            val pcm = ByteArray(samples.size * 2)
            for (i in samples.indices) {
                val value = maxOf(-32768, minOf(32767, Math.round(samples[i] * 32767f)))
                pcm[i * 2] = value.toByte()
                pcm[i * 2 + 1] = (value shr 8).toByte()
            }
            return pcm
        }

        // Double-checked locking on the class monitor, as in Java;
        // synchronized(this) here would lock the Companion instead.
        @Suppress("ReturnCount") // Mechanical conversion; preserves Java DCL control flow.
        private fun environment(): OrtEnvironment {
            val existing = env
            if (existing != null) return existing
            synchronized(TinyVocaOnnxRuntime::class.java) {
                val current = env
                if (current != null) return current
                val created = OrtEnvironment.getEnvironment()
                env = created
                return created
            }
        }
    }
}
