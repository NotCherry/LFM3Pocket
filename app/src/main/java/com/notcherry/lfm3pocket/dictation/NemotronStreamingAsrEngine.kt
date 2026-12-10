package com.notcherry.lfm3pocket.dictation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.content.Context
import java.io.IOException
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.util.concurrent.atomic.AtomicBoolean

enum class LiveLanguageHint(val wireName: String, val localeCode: String) {
    AUTO("auto", "auto"),
    POLISH("pl", "pl-PL"),
    ENGLISH("en", "en-US");

    companion object {
        fun fromWire(raw: String?): LiveLanguageHint =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

/**
 * Cache-aware streaming runner for **NVIDIA Nemotron 3.5 ASR Streaming 0.6B INT8 (560 ms)**
 * executing directly on Hanami's bundled `onnxruntime-android:1.23.2` (zero extra `.so` binaries).
 *
 * Maintains persistent FastConformer attention/conv caches (`cache_last_channel`, `cache_last_time`,
 * `cache_last_channel_len`), a 9-frame mel pre-encode overlap buffer, and persistent RNN-T LSTM
 * decoder states across 560 ms streaming chunks so live Polish (`pl-PL`) and 39 other locales
 * stream continuously with punctuation, capitalization, and 80 ms word timestamps.
 */
class NemotronStreamingAsrEngine private constructor(
    private val env: OrtEnvironment,
    private val encoder: OrtSession,
    private val decoder: OrtSession,
    private val joiner: OrtSession,
    private val idToToken: Array<String>,
    private val encLayers: Int,
    private val encDim: Int,
    private val cacheChannelSize: Int,
    private val cacheTimeSize: Int,
    private val predLayers: Int,
    private val predHidden: Int,
    private val subsamplingFactor: Int,
    private val preEncodeCacheFrames: Int,
    private val chunkMelFrames: Int,
) : AutoCloseable {

    companion object {
        private const val SENTENCEPIECE_SPACE = '\u2581'
        const val MAX_SYMBOLS_PER_STEP = 10
        const val DEFAULT_CHUNK_MEL_FRAMES = 56 // 560 ms @ 10 ms hop
        const val DEFAULT_PRE_ENCODE_FRAMES = 9
        private const val DEFAULT_ENC_LAYERS = 24
        private const val DEFAULT_ENC_DIM = 1024
        private const val DEFAULT_CACHE_CHANNEL = 70
        private const val DEFAULT_CACHE_TIME = 4
        private const val DEFAULT_PRED_LAYERS = 2
        private const val DEFAULT_PRED_HIDDEN = 640
        private const val DEFAULT_SUBSAMPLING = 8

        fun open(
            context: Context,
            store: VerifiedOnnxPackStore,
            numThreads: Int = 4,
        ): NemotronStreamingAsrEngine {
            require(store.isReady()) { "Nemotron 3.5 Streaming ASR pack is not installed" }
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val memInfo = ActivityManager.MemoryInfo()
                am.getMemoryInfo(memInfo)
                if (memInfo.lowMemory) {
                    throw IOException("Device memory is too low to load Nemotron 3.5 Streaming ASR (~750 MB RAM needed)")
                }
            }

            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(numThreads.coerceIn(1, 4))
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            }
            var enc: OrtSession? = null
            var dec: OrtSession? = null
            var joi: OrtSession? = null
            try {
                enc = env.createSession(store.fileFor(NemotronStreamingAsrManifest.ENCODER.fileName).absolutePath, opts)
                dec = env.createSession(store.fileFor(NemotronStreamingAsrManifest.DECODER.fileName).absolutePath, opts)
                joi = env.createSession(store.fileFor(NemotronStreamingAsrManifest.JOINER.fileName).absolutePath, opts)
                val meta = enc.metadata.customMetadata
                val encLayers = meta["num_encoder_layers"]?.toIntOrNull() ?: DEFAULT_ENC_LAYERS
                val encDim = meta["d_model"]?.toIntOrNull() ?: DEFAULT_ENC_DIM
                val cacheCh = meta["cache_last_channel_size"]?.toIntOrNull() ?: DEFAULT_CACHE_CHANNEL
                val cacheTm = meta["cache_last_time_size"]?.toIntOrNull() ?: DEFAULT_CACHE_TIME
                val predLayers = meta["pred_rnn_layers"]?.toIntOrNull() ?: DEFAULT_PRED_LAYERS
                val predHidden = meta["pred_hidden"]?.toIntOrNull() ?: DEFAULT_PRED_HIDDEN
                val subsampling = meta["subsampling_factor"]?.toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_SUBSAMPLING
                val preEncode = meta["pre_encode_cache_size"]?.toIntOrNull()?.takeIf { it >= 0 } ?: DEFAULT_PRE_ENCODE_FRAMES
                val chunkFrames = meta["chunk_size"]?.toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_CHUNK_MEL_FRAMES
                val tokens = ParakeetTdtOnnxEngine.parseTokensFile(
                    store.fileFor(NemotronStreamingAsrManifest.TOKENS.fileName),
                )
                require(tokens.isNotEmpty()) { "Nemotron streaming tokens.txt is empty" }
                return NemotronStreamingAsrEngine(
                    env = env,
                    encoder = enc,
                    decoder = dec,
                    joiner = joi,
                    idToToken = tokens,
                    encLayers = encLayers,
                    encDim = encDim,
                    cacheChannelSize = cacheCh,
                    cacheTimeSize = cacheTm,
                    predLayers = predLayers,
                    predHidden = predHidden,
                    subsamplingFactor = subsampling,
                    preEncodeCacheFrames = preEncode,
                    chunkMelFrames = chunkFrames,
                )
            } catch (t: Throwable) {
                try { joi?.close() } catch (_: Throwable) {}
                try { dec?.close() } catch (_: Throwable) {}
                try { enc?.close() } catch (_: Throwable) {}
                throw t
            } finally {
                try { opts.close() } catch (_: Throwable) {}
            }
        }
    }

    private val vocabSize: Int = idToToken.size
    private val blankId: Int = idToToken.indexOfLast { it == "<blk>" }.takeIf { it >= 0 } ?: (idToToken.size - 1)
    private val frameMs: Long = (subsamplingFactor.toLong() * StreamingMelExtractor.FRAME_SHIFT * 1000L) /
        StreamingMelExtractor.SAMPLE_RATE

    private val encInAudio = encoder.inputNames.firstOrNull { it.contains("audio") || it == "x" } ?: encoder.inputNames.first()
    private val encInLen = encoder.inputNames.firstOrNull { it == "length" || it == "x_lens" }
    private val encInCacheCh = encoder.inputNames.firstOrNull { it.contains("cache_last_channel") && !it.contains("len") }
    private val encInCacheTm = encoder.inputNames.firstOrNull { it.contains("cache_last_time") }
    private val encInCacheLen = encoder.inputNames.firstOrNull { it.contains("cache_last_channel_len") }
    private val encInPrompt = encoder.inputNames.firstOrNull { it.contains("prompt") || it.contains("lang") }

    private val decInTargets = decoder.inputNames.firstOrNull { it == "targets" || it == "y" } ?: decoder.inputNames.first()
    private val decInLen = decoder.inputNames.firstOrNull { it.contains("length") }
    private val decInState0 = decoder.inputNames.firstOrNull { it.contains("state") && it.endsWith("1") }
        ?: decoder.inputNames.elementAtOrNull(2)
    private val decInState1 = decoder.inputNames.firstOrNull { it.contains("state") && it.endsWith("2") }
        ?: decoder.inputNames.elementAtOrNull(3)

    private val joinInEnc = joiner.inputNames.firstOrNull { it.contains("enc") } ?: joiner.inputNames.first()
    private val joinInDec = joiner.inputNames.firstOrNull { it.contains("dec") } ?: joiner.inputNames.elementAt(1)

    // Persistent streaming state across 560 ms chunks
    private var cacheChannel = FloatArray(encLayers * 1 * cacheChannelSize * encDim)
    private var cacheTime = FloatArray(encLayers * 1 * encDim * cacheTimeSize)
    private var cacheChannelLen = 0L
    private var preEncodeMel = FloatArray(preEncodeCacheFrames * StreamingMelExtractor.NUM_MEL_BINS)
    private var decState0 = FloatArray(predLayers * 1 * predHidden)
    private var decState1 = FloatArray(predLayers * 1 * predHidden)
    private var decOut = FloatArray(0)
    private var globalEncFrame = 0
    private var pendingWordText = StringBuilder()
    private var pendingWordStartFrame = 0
    private var pendingWordEndFrame = 0
    private var initialized = false

    fun reset() {
        cacheChannel.fill(0f)
        cacheTime.fill(0f)
        cacheChannelLen = 0L
        preEncodeMel.fill(0f)
        decState0.fill(0f)
        decState1.fill(0f)
        decOut = FloatArray(0)
        globalEncFrame = 0
        pendingWordText.setLength(0)
        pendingWordStartFrame = 0
        pendingWordEndFrame = 0
        initialized = false
    }

    /**
     * Feeds a [StreamingMelExtractor.MelChunk] (typically 56 frames = 560 ms) through the
     * cache-aware FastConformer encoder and persistent RNN-T decoder, returning newly completed
     * [TimedWord]s for this step.
     */
    fun acceptMelChunk(
        melChunk: StreamingMelExtractor.MelChunk,
        languageHint: LiveLanguageHint = LiveLanguageHint.AUTO,
        cancelled: AtomicBoolean = AtomicBoolean(false),
    ): List<TimedWord> {
        if (cancelled.get() || melChunk.frameCount <= 0) return emptyList()
        if (!initialized) {
            val initStep = runDecoderStep(blankId, decState0, decState1)
            decOut = initStep.decOut
            initialized = true
        }

        // Prepend preEncodeCacheFrames (9 frames) of mel carryover -> [1, 128, preEncode + T]
        val totalFrames = preEncodeCacheFrames + melChunk.frameCount
        val channelFirst = FloatArray(StreamingMelExtractor.NUM_MEL_BINS * totalFrames)
        for (t in 0 until preEncodeCacheFrames) {
            val srcOff = t * StreamingMelExtractor.NUM_MEL_BINS
            for (m in 0 until StreamingMelExtractor.NUM_MEL_BINS) {
                channelFirst[m * totalFrames + t] = preEncodeMel[srcOff + m]
            }
        }
        for (t in 0 until melChunk.frameCount) {
            val srcOff = t * StreamingMelExtractor.NUM_MEL_BINS
            for (m in 0 until StreamingMelExtractor.NUM_MEL_BINS) {
                channelFirst[m * totalFrames + preEncodeCacheFrames + t] = melChunk.frameMajor[srcOff + m]
            }
        }
        // Save trailing preEncodeCacheFrames for next step
        if (preEncodeCacheFrames > 0) {
            val bins = StreamingMelExtractor.NUM_MEL_BINS
            val keepFrom = (melChunk.frameCount - preEncodeCacheFrames).coerceAtLeast(0)
            val keepCount = melChunk.frameCount - keepFrom
            if (keepCount < preEncodeCacheFrames) {
                val shift = preEncodeCacheFrames - keepCount
                System.arraycopy(preEncodeMel, keepCount * bins, preEncodeMel, 0, shift * bins)
                System.arraycopy(melChunk.frameMajor, keepFrom * bins, preEncodeMel, shift * bins, keepCount * bins)
            } else {
                System.arraycopy(melChunk.frameMajor, keepFrom * bins, preEncodeMel, 0, preEncodeCacheFrames * bins)
            }
        }

        val encOutFlat: FloatArray
        val encOutDim: Int
        val encOutFrames: Int

        val inputs = LinkedHashMap<String, OnnxTensor>()
        try {
            inputs[encInAudio] = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(channelFirst),
                longArrayOf(1L, StreamingMelExtractor.NUM_MEL_BINS.toLong(), totalFrames.toLong()),
            )
            if (encInLen != null) {
                inputs[encInLen] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(totalFrames.toLong())), longArrayOf(1L))
            }
            if (encInCacheCh != null) {
                inputs[encInCacheCh] = OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(cacheChannel),
                    longArrayOf(encLayers.toLong(), 1L, cacheChannelSize.toLong(), encDim.toLong()),
                )
            }
            if (encInCacheTm != null) {
                inputs[encInCacheTm] = OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(cacheTime),
                    longArrayOf(encLayers.toLong(), 1L, encDim.toLong(), cacheTimeSize.toLong()),
                )
            }
            if (encInCacheLen != null) {
                inputs[encInCacheLen] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(cacheChannelLen)), longArrayOf(1L))
            }
            if (encInPrompt != null) {
                val promptId = when (languageHint) {
                    LiveLanguageHint.AUTO -> 0L
                    LiveLanguageHint.POLISH -> 1L
                    LiveLanguageHint.ENGLISH -> 0L
                }
                inputs[encInPrompt] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(promptId)), longArrayOf(1L))
            }

            encoder.run(inputs).use { res ->
                val outTensor = res[0] as OnnxTensor
                val shape = outTensor.info.shape
                encOutDim = shape[1].toInt()
                val tensorFrames = shape[2].toInt()
                val reportedLen = if (res.size() >= 2) {
                    (res[1] as? OnnxTensor)?.longBuffer?.let { lb -> if (lb.hasRemaining()) lb.get().toInt() else tensorFrames }
                        ?: tensorFrames
                } else {
                    tensorFrames
                }
                encOutFrames = reportedLen.coerceIn(0, tensorFrames)
                val fb = outTensor.floatBuffer
                encOutFlat = FloatArray(fb.remaining())
                fb.get(encOutFlat)

                // Thread updated encoder caches into next streaming step
                if (res.size() >= 5) {
                    val chBuf = (res[2] as? OnnxTensor)?.floatBuffer
                    if (chBuf != null && chBuf.remaining() == cacheChannel.size) chBuf.get(cacheChannel)
                    val tmBuf = (res[3] as? OnnxTensor)?.floatBuffer
                    if (tmBuf != null && tmBuf.remaining() == cacheTime.size) tmBuf.get(cacheTime)
                    val lenBuf = (res[4] as? OnnxTensor)?.longBuffer
                    if (lenBuf != null && lenBuf.hasRemaining()) {
                        cacheChannelLen = lenBuf.get().coerceIn(0L, cacheChannelSize.toLong())
                    }
                }
            }
        } finally {
            inputs.values.forEach { t -> try { t.close() } catch (_: Throwable) {} }
        }

        if (encOutFrames <= 0 || cancelled.get()) return emptyList()

        // Greedy RNN-T decoding across encOutFrames
        val emittedWords = ArrayList<TimedWord>()
        val encFrameSlice = FloatArray(encOutDim)
        val encFrameShape = longArrayOf(1L, encOutDim.toLong(), 1L)
        val decFrameShape = longArrayOf(1L, decOut.size.toLong(), 1L)
        val tensorStride = encOutFlat.size / encOutDim

        for (f in 0 until encOutFrames) {
            if (cancelled.get()) break
            for (d in 0 until encOutDim) encFrameSlice[d] = encOutFlat[d * tensorStride + f]
            var symbolsOnStep = 0
            while (symbolsOnStep < MAX_SYMBOLS_PER_STEP) {
                if (cancelled.get()) break
                val logits = runJoinerStep(encFrameSlice, encFrameShape, decOut, decFrameShape)
                val tokId = argmax(logits, vocabSize)
                if (tokId == blankId) break
                val absFrame = globalEncFrame + f
                appendTokenToWords(tokId, absFrame, emittedWords)
                val nextDec = runDecoderStep(tokId, decState0, decState1)
                decState0 = nextDec.nextState0
                decState1 = nextDec.nextState1
                decOut = nextDec.decOut
                symbolsOnStep++
            }
        }
        globalEncFrame += encOutFrames
        return emittedWords
    }

    /** Flushes any trailing unfinished word buffer when live recording stops. */
    fun flush(): List<TimedWord> {
        val text = pendingWordText.toString().trim()
        pendingWordText.setLength(0)
        if (text.isEmpty()) return emptyList()
        val startMs = (pendingWordStartFrame.toLong() * frameMs).coerceAtLeast(0L)
        val endMs = (maxOf(pendingWordEndFrame, pendingWordStartFrame + 1).toLong() * frameMs).coerceAtLeast(startMs)
        return listOf(TimedWord(text = text, startMs = startMs, endMs = endMs))
    }

    private fun appendTokenToWords(tokenId: Int, absFrame: Int, out: MutableList<TimedWord>) {
        if (tokenId !in idToToken.indices) return
        val rawTok = idToToken[tokenId]
        if (rawTok.isEmpty() || rawTok == "<unk>" || rawTok == "<pad>" || rawTok == "<blk>") return
        if (rawTok.startsWith("<|") && rawTok.endsWith("|>")) return

        val startsNewWord = rawTok.startsWith(SENTENCEPIECE_SPACE)
        val piece = rawTok.replace(SENTENCEPIECE_SPACE, ' ').trim()
        if (piece.isEmpty()) return

        if (startsNewWord && pendingWordText.isNotEmpty()) {
            val word = pendingWordText.toString().trim()
            if (word.isNotEmpty()) {
                val startMs = (pendingWordStartFrame.toLong() * frameMs).coerceAtLeast(0L)
                val endMs = (maxOf(pendingWordEndFrame, pendingWordStartFrame + 1).toLong() * frameMs).coerceAtLeast(startMs)
                out.add(TimedWord(text = word, startMs = startMs, endMs = endMs))
            }
            pendingWordText.setLength(0)
        }
        if (pendingWordText.isEmpty()) {
            pendingWordStartFrame = absFrame
            pendingWordEndFrame = absFrame + 1
        } else {
            pendingWordEndFrame = maxOf(pendingWordEndFrame, absFrame + 1)
        }
        pendingWordText.append(piece)
    }

    private data class DecoderStep(
        val decOut: FloatArray,
        val nextState0: FloatArray,
        val nextState1: FloatArray,
    )

    private fun runDecoderStep(token: Int, state0: FloatArray, state1: FloatArray): DecoderStep {
        val stateShape = longArrayOf(predLayers.toLong(), 1L, predHidden.toLong())
        val map = LinkedHashMap<String, OnnxTensor>()
        try {
            map[decInTargets] = OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(token)), longArrayOf(1L, 1L))
            if (decInLen != null) {
                map[decInLen] = OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(1)), longArrayOf(1L))
            }
            if (decInState0 != null) {
                map[decInState0] = OnnxTensor.createTensor(env, FloatBuffer.wrap(state0), stateShape)
            }
            if (decInState1 != null) {
                map[decInState1] = OnnxTensor.createTensor(env, FloatBuffer.wrap(state1), stateShape)
            }
            decoder.run(map).use { res ->
                val outBuf = (res[0] as OnnxTensor).floatBuffer
                val outArr = FloatArray(outBuf.remaining()).also { outBuf.get(it) }
                val s0Idx = if (res.size() >= 4) 2 else 1
                val s1Idx = if (res.size() >= 4) 3 else 2
                val ns0 = (res[s0Idx] as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } }
                val ns1 = (res[s1Idx] as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } }
                return DecoderStep(outArr, ns0, ns1)
            }
        } finally {
            map.values.forEach { t -> try { t.close() } catch (_: Throwable) {} }
        }
    }

    private fun runJoinerStep(
        encSlice: FloatArray,
        encShape: LongArray,
        decOut: FloatArray,
        decShape: LongArray,
    ): FloatArray {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(encSlice), encShape).use { eTensor ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(decOut), decShape).use { dTensor ->
                joiner.run(mapOf(joinInEnc to eTensor, joinInDec to dTensor)).use { res ->
                    val lb = (res[0] as OnnxTensor).floatBuffer
                    return FloatArray(lb.remaining()).also { lb.get(it) }
                }
            }
        }
    }

    private fun argmax(values: FloatArray, limit: Int): Int {
        var bestIdx = 0
        var bestVal = Float.NEGATIVE_INFINITY
        val end = minOf(values.size, limit)
        for (i in 0 until end) {
            if (values[i] > bestVal) {
                bestVal = values[i]
                bestIdx = i
            }
        }
        return bestIdx
    }

    override fun close() {
        try { joiner.close() } catch (_: Throwable) {}
        try { decoder.close() } catch (_: Throwable) {}
        try { encoder.close() } catch (_: Throwable) {}
    }
}
