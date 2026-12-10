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
import java.util.Locale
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
 * `cache_last_channel_len`), a 9-frame mel pre-encode overlap buffer, fixed-[chunkMelFrames] chunk
 * slicing, metadata-driven `prompt_index` language conditioning, and persistent RNN-T LSTM decoder
 * states across 560 ms streaming chunks.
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
    val chunkMelFrames: Int,
    private val promptTable: PromptTable,
    private val ioNames: ValidatedIoNames,
) : AutoCloseable {

    /**
     * Metadata-backed language-prompt table parsed from sherpa-onnx's `prompt_dictionary` and
     * `auto_prompt_id` custom metadata on `encoder.int8.onnx`. Never guesses language IDs.
     */
    internal data class PromptTable(
        val localeToId: Map<String, Long>,
        val autoPromptId: Long?,
    ) {
        fun resolveOrThrow(hint: LiveLanguageHint): Long {
            if (hint == LiveLanguageHint.AUTO) {
                return autoPromptId
                    ?: localeToId["auto"]
                    ?: throw IOException("Nemotron encoder metadata is missing auto_prompt_id for AUTO language mode")
            }
            val candidates = listOf(
                hint.localeCode.lowercase(Locale.US),
                hint.wireName.lowercase(Locale.US),
                hint.localeCode.replace('-', '_').lowercase(Locale.US),
            )
            for (key in candidates) {
                localeToId[key]?.let { return it }
            }
            // Prefix match e.g. "pl" -> "pl-pl"
            val prefix = "${hint.wireName.lowercase(Locale.US)}-"
            localeToId.entries.firstOrNull { it.key.startsWith(prefix) }?.let { return it.value }
            throw IOException(
                "Nemotron encoder prompt_dictionary does not contain language '${hint.localeCode}' " +
                    "(available: ${localeToId.keys.take(8)})",
            )
        }

        companion object {
            private val ENTRY_REGEX = Regex(""""?([A-Za-z0-9_-]+)"?\s*[:=]\s*(\d+)""")

            fun fromMetadata(meta: Map<String, String>): PromptTable {
                val autoId = meta["auto_prompt_id"]?.trim()?.toLongOrNull()
                val rawDict = meta["prompt_dictionary"] ?: meta["language_to_prompt_id"] ?: ""
                val map = LinkedHashMap<String, Long>()
                for (m in ENTRY_REGEX.findAll(rawDict)) {
                    val key = m.groupValues[1].trim().lowercase(Locale.US)
                    val id = m.groupValues[2].toLongOrNull() ?: continue
                    map[key] = id
                }
                return PromptTable(localeToId = map, autoPromptId = autoId)
            }
        }
    }

    /**
     * Buffers variable-sized incoming mel chunks (e.g. 54-frame first chunk, 112-frame throttled
     * chunk, or short tail) and emits **exact** [chunkFrames]-sized slices so cache-aware
     * FastConformer always receives its exact exported chunk length.
     */
    internal class FixedMelChunker(
        val chunkFrames: Int,
        private val melBins: Int = StreamingMelExtractor.NUM_MEL_BINS,
    ) {
        private var buf = FloatArray(0)
        private var count = 0

        fun bufferedFrames(): Int = count

        fun reset() {
            buf = FloatArray(0)
            count = 0
        }

        fun push(melChunk: StreamingMelExtractor.MelChunk): List<FloatArray> {
            if (melChunk.frameCount <= 0) return emptyList()
            val needed = (count + melChunk.frameCount) * melBins
            if (buf.size < needed) {
                buf = buf.copyOf(maxOf(needed, buf.size * 2))
            }
            System.arraycopy(melChunk.frameMajor, 0, buf, count * melBins, melChunk.frameCount * melBins)
            count += melChunk.frameCount

            val out = ArrayList<FloatArray>()
            while (count >= chunkFrames) {
                val slice = FloatArray(chunkFrames * melBins)
                System.arraycopy(buf, 0, slice, 0, slice.size)
                out.add(slice)
                val rem = count - chunkFrames
                if (rem > 0) {
                    System.arraycopy(buf, chunkFrames * melBins, buf, 0, rem * melBins)
                }
                count = rem
            }
            return out
        }

        /**
         * Returns a single zero-padded [chunkFrames]-sized slice containing any remaining buffered
         * frames (or `null` if no buffered frames remain and [forceSilencePad] is false).
         */
        fun flushPadded(forceSilencePad: Boolean = false): FloatArray? {
            if (count <= 0 && !forceSilencePad) return null
            val slice = FloatArray(chunkFrames * melBins)
            if (count > 0) {
                val copyFrames = minOf(count, chunkFrames)
                System.arraycopy(buf, 0, slice, 0, copyFrames * melBins)
                count = 0
            }
            return slice
        }
    }

    internal data class ValidatedIoNames(
        val encInAudio: String,
        val encInLen: String?,
        val encInCacheCh: String,
        val encInCacheTm: String,
        val encInCacheLen: String,
        val encInPrompt: String?,
        val encOutAudio: String,
        val encOutLen: String?,
        val encOutCacheCh: String,
        val encOutCacheTm: String,
        val encOutCacheLen: String,
        val decInTargets: String,
        val decInLen: String?,
        val decInState0: String,
        val decInState1: String,
        val decOut: String,
        val decOutState0: String,
        val decOutState1: String,
        val joinInEnc: String,
        val joinInDec: String,
        val joinOut: String,
    )

    companion object {
        private const val SENTENCEPIECE_SPACE = '\u2581'
        const val MAX_SYMBOLS_PER_STEP = 10
        const val DEFAULT_CHUNK_MEL_FRAMES = 56 // 560 ms @ 10 ms hop
        const val DEFAULT_PRE_ENCODE_FRAMES = 9
        private const val DEFAULT_ENC_LAYERS = 24
        private const val DEFAULT_ENC_DIM = 1024
        private const val DEFAULT_CACHE_CHANNEL = 56 // Multilingual Nemotron 3.5 att_context_size=[56, 6]
        private const val DEFAULT_CACHE_TIME = 4
        private const val DEFAULT_PRED_LAYERS = 2
        private const val DEFAULT_PRED_HIDDEN = 640
        private const val DEFAULT_SUBSAMPLING = 8

        internal fun validateIoNames(
            encInputs: Set<String>,
            encOutputs: Set<String>,
            decInputs: Set<String>,
            decOutputs: Set<String>,
            joinInputs: Set<String>,
            joinOutputs: Set<String>,
        ): ValidatedIoNames {
            fun req(set: Set<String>, label: String, predicate: (String) -> Boolean): String =
                set.firstOrNull(predicate)
                    ?: throw IOException("Nemotron ONNX graph missing required $label (available: $set)")

            val encInAudio = req(encInputs, "encoder audio input") { it == "audio_signal" || it == "x" || it.contains("audio") }
            val encInLen = encInputs.firstOrNull { it == "length" || it == "x_lens" }
            val encInCacheCh = req(encInputs, "encoder cache_last_channel input") { it.contains("cache_last_channel") && !it.contains("len") }
            val encInCacheTm = req(encInputs, "encoder cache_last_time input") { it.contains("cache_last_time") }
            val encInCacheLen = req(encInputs, "encoder cache_last_channel_len input") { it.contains("cache_last_channel_len") }
            val encInPrompt = encInputs.firstOrNull { it == "prompt_index" || it.contains("prompt") || it.contains("lang") }

            val encOutAudio = req(encOutputs, "encoder outputs") { it == "outputs" || it == "encoder_out" || (!it.contains("cache") && !it.contains("len")) }
            val encOutLen = encOutputs.firstOrNull { it == "encoded_lengths" || it == "out_lens" || (it.contains("len") && !it.contains("cache")) }
            val encOutCacheCh = req(encOutputs, "encoder cache_last_channel_next output") { it.contains("cache_last_channel") && !it.contains("len") }
            val encOutCacheTm = req(encOutputs, "encoder cache_last_time_next output") { it.contains("cache_last_time") }
            val encOutCacheLen = req(encOutputs, "encoder cache_last_channel_len_next output") { it.contains("cache_last_channel_len") }

            val decInTargets = req(decInputs, "decoder targets input") { it == "targets" || it == "y" }
            val decInLen = decInputs.firstOrNull { it.contains("length") }
            val decInState0 = req(decInputs, "decoder state0 input") { it.contains("state") && (it.endsWith("1") || it.endsWith("0") || it.contains("h")) }
            val decInState1 = req(decInputs, "decoder state1 input") { it != decInState0 && it.contains("state") }

            val decOut = req(decOutputs, "decoder output") { !it.contains("state") && !it.contains("len") }
            val decOutState0 = req(decOutputs, "decoder next state0 output") { it.contains("state") && (it.endsWith("1") || it.endsWith("0") || it.contains("h")) }
            val decOutState1 = req(decOutputs, "decoder next state1 output") { it != decOutState0 && it.contains("state") }

            val joinInEnc = req(joinInputs, "joiner encoder input") { it.contains("enc") }
            val joinInDec = req(joinInputs, "joiner decoder input") { it.contains("dec") }
            val joinOut = joinOutputs.firstOrNull()
                ?: throw IOException("Nemotron joiner ONNX graph has no outputs")

            return ValidatedIoNames(
                encInAudio = encInAudio,
                encInLen = encInLen,
                encInCacheCh = encInCacheCh,
                encInCacheTm = encInCacheTm,
                encInCacheLen = encInCacheLen,
                encInPrompt = encInPrompt,
                encOutAudio = encOutAudio,
                encOutLen = encOutLen,
                encOutCacheCh = encOutCacheCh,
                encOutCacheTm = encOutCacheTm,
                encOutCacheLen = encOutCacheLen,
                decInTargets = decInTargets,
                decInLen = decInLen,
                decInState0 = decInState0,
                decInState1 = decInState1,
                decOut = decOut,
                decOutState0 = decOutState0,
                decOutState1 = decOutState1,
                joinInEnc = joinInEnc,
                joinInDec = joinInDec,
                joinOut = joinOut,
            )
        }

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

                val ioNames = validateIoNames(
                    encInputs = enc.inputNames,
                    encOutputs = enc.outputNames,
                    decInputs = dec.inputNames,
                    decOutputs = dec.outputNames,
                    joinInputs = joi.inputNames,
                    joinOutputs = joi.outputNames,
                )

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
                val promptTable = PromptTable.fromMetadata(meta)
                if (ioNames.encInPrompt != null) {
                    // Fail fast in open() if prompt_index is required but metadata lacks auto_prompt_id
                    promptTable.resolveOrThrow(LiveLanguageHint.AUTO)
                }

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
                    promptTable = promptTable,
                    ioNames = ioNames,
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

    // Persistent streaming state across fixed chunkMelFrames steps
    private val melChunker = FixedMelChunker(chunkMelFrames)
    private var cacheChannel = FloatArray(encLayers * 1 * cacheChannelSize * encDim)
    private var cacheTime = FloatArray(encLayers * 1 * encDim * cacheTimeSize)
    private var cacheChannelLen = 0L
    private var preEncodeMel = FloatArray(preEncodeCacheFrames * StreamingMelExtractor.NUM_MEL_BINS)
    private var decState0 = FloatArray(predLayers * 1 * predHidden)
    private var decState1 = FloatArray(predLayers * 1 * predHidden)
    private var decOut = FloatArray(0)
    private var globalEncFrame = 0
    private var timeOffsetMs = 0L
    private var pendingWordText = StringBuilder()
    private var pendingWordStartFrame = 0
    private var pendingWordEndFrame = 0
    private var initialized = false

    fun reset() {
        melChunker.reset()
        cacheChannel.fill(0f)
        cacheTime.fill(0f)
        cacheChannelLen = 0L
        preEncodeMel.fill(0f)
        decState0.fill(0f)
        decState1.fill(0f)
        decOut = FloatArray(0)
        globalEncFrame = 0
        timeOffsetMs = 0L
        pendingWordText.setLength(0)
        pendingWordStartFrame = 0
        pendingWordEndFrame = 0
        initialized = false
    }

    /** Advances word timestamps when ring-buffer overflow drops live-preview audio. */
    fun advanceTimeOffsetMs(gapMs: Long) {
        if (gapMs > 0L) timeOffsetMs += gapMs
    }

    /**
     * Feeds a [StreamingMelExtractor.MelChunk] into the fixed-size [chunkMelFrames] chunker and
     * runs one or more exact [chunkMelFrames]-frame encoder + RNN-T decode steps.
     */
    fun acceptMelChunk(
        melChunk: StreamingMelExtractor.MelChunk,
        languageHint: LiveLanguageHint = LiveLanguageHint.AUTO,
        cancelled: AtomicBoolean = AtomicBoolean(false),
    ): List<TimedWord> {
        if (cancelled.get() || melChunk.frameCount <= 0) return emptyList()
        val fixedSlices = melChunker.push(melChunk)
        if (fixedSlices.isEmpty()) return emptyList()

        val allEmitted = ArrayList<TimedWord>()
        for (slice in fixedSlices) {
            if (cancelled.get()) break
            allEmitted.addAll(runFixedMelSlice(slice, languageHint, cancelled))
        }
        return allEmitted
    }

    /**
     * Zero-pads any buffered tail mel frames (plus one lookahead silence chunk so right-context
     * words in the final ~0.5 s are emitted), runs the encoder/decoder, and flushes any trailing
     * unfinished word buffer.
     */
    fun flush(
        languageHint: LiveLanguageHint = LiveLanguageHint.AUTO,
        cancelled: AtomicBoolean = AtomicBoolean(false),
    ): List<TimedWord> {
        val out = ArrayList<TimedWord>()
        if (!cancelled.get()) {
            val tailSlice = melChunker.flushPadded(forceSilencePad = initialized)
            if (tailSlice != null) {
                out.addAll(runFixedMelSlice(tailSlice, languageHint, cancelled))
            }
        }
        val text = pendingWordText.toString().trim()
        pendingWordText.setLength(0)
        if (text.isNotEmpty()) {
            val startMs = timeOffsetMs + (pendingWordStartFrame.toLong() * frameMs).coerceAtLeast(0L)
            val endMs = (timeOffsetMs + maxOf(pendingWordEndFrame, pendingWordStartFrame + 1).toLong() * frameMs)
                .coerceAtLeast(startMs)
            out.add(TimedWord(text = text, startMs = startMs, endMs = endMs))
        }
        return out
    }

    private fun runFixedMelSlice(
        frameMajorSlice: FloatArray,
        languageHint: LiveLanguageHint,
        cancelled: AtomicBoolean,
    ): List<TimedWord> {
        if (cancelled.get()) return emptyList()
        if (!initialized) {
            val initStep = runDecoderStep(blankId, decState0, decState1)
            decOut = initStep.decOut
            initialized = true
        }

        val bins = StreamingMelExtractor.NUM_MEL_BINS
        val totalFrames = preEncodeCacheFrames + chunkMelFrames
        val channelFirst = FloatArray(bins * totalFrames)
        for (t in 0 until preEncodeCacheFrames) {
            val srcOff = t * bins
            for (m in 0 until bins) {
                channelFirst[m * totalFrames + t] = preEncodeMel[srcOff + m]
            }
        }
        for (t in 0 until chunkMelFrames) {
            val srcOff = t * bins
            for (m in 0 until bins) {
                channelFirst[m * totalFrames + preEncodeCacheFrames + t] = frameMajorSlice[srcOff + m]
            }
        }
        // Save trailing preEncodeCacheFrames for next step
        if (preEncodeCacheFrames > 0) {
            val keepFrom = (chunkMelFrames - preEncodeCacheFrames).coerceAtLeast(0)
            val keepCount = chunkMelFrames - keepFrom
            if (keepCount < preEncodeCacheFrames) {
                val shift = preEncodeCacheFrames - keepCount
                System.arraycopy(preEncodeMel, keepCount * bins, preEncodeMel, 0, shift * bins)
                System.arraycopy(frameMajorSlice, keepFrom * bins, preEncodeMel, shift * bins, keepCount * bins)
            } else {
                System.arraycopy(frameMajorSlice, keepFrom * bins, preEncodeMel, 0, preEncodeCacheFrames * bins)
            }
        }

        val encOutFlat: FloatArray
        val encOutDim: Int
        val encOutFrames: Int

        val inputs = LinkedHashMap<String, OnnxTensor>()
        try {
            inputs[ioNames.encInAudio] = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(channelFirst),
                longArrayOf(1L, bins.toLong(), totalFrames.toLong()),
            )
            ioNames.encInLen?.let { name ->
                inputs[name] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(totalFrames.toLong())), longArrayOf(1L))
            }
            inputs[ioNames.encInCacheCh] = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(cacheChannel),
                longArrayOf(encLayers.toLong(), 1L, cacheChannelSize.toLong(), encDim.toLong()),
            )
            inputs[ioNames.encInCacheTm] = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(cacheTime),
                longArrayOf(encLayers.toLong(), 1L, encDim.toLong(), cacheTimeSize.toLong()),
            )
            inputs[ioNames.encInCacheLen] = OnnxTensor.createTensor(
                env,
                LongBuffer.wrap(longArrayOf(cacheChannelLen)),
                longArrayOf(1L),
            )
            ioNames.encInPrompt?.let { name ->
                val promptId = promptTable.resolveOrThrow(languageHint)
                inputs[name] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(promptId)), longArrayOf(1L))
            }

            encoder.run(inputs).use { res ->
                val outTensor = res.get(ioNames.encOutAudio).orElseThrow {
                    IOException("Missing encoder output '${ioNames.encOutAudio}'")
                } as OnnxTensor
                val shape = outTensor.info.shape
                encOutDim = shape[1].toInt()
                val tensorFrames = shape[2].toInt()
                val reportedLen = ioNames.encOutLen?.let { lenName ->
                    (res.get(lenName).orElse(null) as? OnnxTensor)?.longBuffer?.let { lb ->
                        if (lb.hasRemaining()) lb.get().toInt() else tensorFrames
                    }
                } ?: tensorFrames
                encOutFrames = reportedLen.coerceIn(0, tensorFrames)
                val fb = outTensor.floatBuffer
                encOutFlat = FloatArray(fb.remaining())
                fb.get(encOutFlat)

                // Read updated encoder caches strictly by name and fail fast on shape mismatch
                val chBuf = (res.get(ioNames.encOutCacheCh).orElseThrow {
                    IOException("Missing encoder output '${ioNames.encOutCacheCh}'")
                } as OnnxTensor).floatBuffer
                if (chBuf.remaining() != cacheChannel.size) {
                    throw IOException("Encoder cache_last_channel size mismatch: got ${chBuf.remaining()}, expected ${cacheChannel.size}")
                }
                chBuf.get(cacheChannel)

                val tmBuf = (res.get(ioNames.encOutCacheTm).orElseThrow {
                    IOException("Missing encoder output '${ioNames.encOutCacheTm}'")
                } as OnnxTensor).floatBuffer
                if (tmBuf.remaining() != cacheTime.size) {
                    throw IOException("Encoder cache_last_time size mismatch: got ${tmBuf.remaining()}, expected ${cacheTime.size}")
                }
                tmBuf.get(cacheTime)

                val lenBuf = (res.get(ioNames.encOutCacheLen).orElseThrow {
                    IOException("Missing encoder output '${ioNames.encOutCacheLen}'")
                } as OnnxTensor).longBuffer
                if (!lenBuf.hasRemaining()) {
                    throw IOException("Encoder cache_last_channel_len output is empty")
                }
                cacheChannelLen = lenBuf.get().coerceIn(0L, cacheChannelSize.toLong())
            }
        } finally {
            inputs.values.forEach { t -> try { t.close() } catch (_: Throwable) {} }
        }

        if (encOutFrames <= 0 || cancelled.get()) return emptyList()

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
                val startMs = timeOffsetMs + (pendingWordStartFrame.toLong() * frameMs).coerceAtLeast(0L)
                val endMs = (timeOffsetMs + maxOf(pendingWordEndFrame, pendingWordStartFrame + 1).toLong() * frameMs)
                    .coerceAtLeast(startMs)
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
            map[ioNames.decInTargets] = OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(token)), longArrayOf(1L, 1L))
            ioNames.decInLen?.let { name ->
                map[name] = OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(1)), longArrayOf(1L))
            }
            map[ioNames.decInState0] = OnnxTensor.createTensor(env, FloatBuffer.wrap(state0), stateShape)
            map[ioNames.decInState1] = OnnxTensor.createTensor(env, FloatBuffer.wrap(state1), stateShape)
            decoder.run(map).use { res ->
                val outBuf = (res.get(ioNames.decOut).orElseThrow {
                    IOException("Missing decoder output '${ioNames.decOut}'")
                } as OnnxTensor).floatBuffer
                val outArr = FloatArray(outBuf.remaining()).also { outBuf.get(it) }
                val ns0 = (res.get(ioNames.decOutState0).orElseThrow {
                    IOException("Missing decoder output '${ioNames.decOutState0}'")
                } as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } }
                val ns1 = (res.get(ioNames.decOutState1).orElseThrow {
                    IOException("Missing decoder output '${ioNames.decOutState1}'")
                } as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } }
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
                joiner.run(mapOf(ioNames.joinInEnc to eTensor, ioNames.joinInDec to dTensor)).use { res ->
                    val lb = (res.get(ioNames.joinOut).orElseThrow {
                        IOException("Missing joiner output '${ioNames.joinOut}'")
                    } as OnnxTensor).floatBuffer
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
