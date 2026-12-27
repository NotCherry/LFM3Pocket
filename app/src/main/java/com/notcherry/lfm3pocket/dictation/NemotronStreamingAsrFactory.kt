package com.notcherry.lfm3pocket.dictation

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.content.Context
import java.io.IOException

internal object NemotronStreamingAsrFactory {
    private const val DEFAULT_ENC_LAYERS = 24
    private const val DEFAULT_ENC_DIM = 1024
    private const val DEFAULT_CACHE_CHANNEL = 56 // Multilingual Nemotron 3.5 att_context_size=[56, 6]
    private const val DEFAULT_CACHE_TIME = 8 // FastConformer conv_context_size[0]
    private const val DEFAULT_PRED_LAYERS = 2
    private const val DEFAULT_PRED_HIDDEN = 640
    private const val DEFAULT_SUBSAMPLING = 8

    internal data class EncoderConfig(
        val encLayers: Int,
        val encDim: Int,
        val cacheChannelDim1: Int,
        val cacheChannelDim2: Int,
        val cacheChannelDim3: Int,
        val cacheTimeDim1: Int,
        val cacheTimeDim2: Int,
        val cacheTimeDim3: Int,
        val predLayers: Int,
        val predHidden: Int,
        val subsamplingFactor: Int,
        val preEncodeCacheFrames: Int,
        val chunkMelFrames: Int,
    )

    private fun metaInt(
        meta: Map<String, String>,
        primaryKey: String,
        fallbackKey: String? = null,
        default: Int,
        minValue: Int = 1,
    ): Int {
        val primary = meta[primaryKey]?.toIntOrNull()?.takeIf { it >= minValue }
        if (primary != null) return primary
        val fallback = fallbackKey?.let { meta[it]?.toIntOrNull()?.takeIf { v -> v >= minValue } }
        return fallback ?: default
    }

    /**
     * Parses sherpa-onnx's exported encoder metadata (`window_size`, `chunk_shift`,
     * `cache_last_channel_dim1/2/3`, `cache_last_time_dim1/2/3`, `pred_rnn_layers`,
     * `pred_hidden`, `subsampling_factor`) with safe fallbacks for older key names.
     */
    internal fun parseEncoderConfig(meta: Map<String, String>): EncoderConfig {
        val ch1 = metaInt(meta, "cache_last_channel_dim1", "num_encoder_layers", DEFAULT_ENC_LAYERS)
        val ch2 = metaInt(meta, "cache_last_channel_dim2", "cache_last_channel_size", DEFAULT_CACHE_CHANNEL)
        val ch3 = metaInt(meta, "cache_last_channel_dim3", "d_model", DEFAULT_ENC_DIM)
        val tm1 = metaInt(meta, "cache_last_time_dim1", default = ch1)
        val tm2 = metaInt(meta, "cache_last_time_dim2", default = ch3)
        val tm3 = metaInt(meta, "cache_last_time_dim3", "cache_last_time_size", DEFAULT_CACHE_TIME)
        val chunkFrames = metaInt(
            meta,
            "chunk_shift",
            "chunk_size",
            NemotronStreamingAsrEngine.DEFAULT_CHUNK_MEL_FRAMES,
        )
        val windowSize = meta["window_size"]?.toIntOrNull()?.takeIf { it >= chunkFrames }
        val preEncodeDefault = windowSize?.let { it - chunkFrames }
            ?: NemotronStreamingAsrEngine.DEFAULT_PRE_ENCODE_FRAMES
        return EncoderConfig(
            encLayers = ch1,
            encDim = ch3,
            cacheChannelDim1 = ch1,
            cacheChannelDim2 = ch2,
            cacheChannelDim3 = ch3,
            cacheTimeDim1 = tm1,
            cacheTimeDim2 = tm2,
            cacheTimeDim3 = tm3,
            predLayers = metaInt(meta, "pred_rnn_layers", default = DEFAULT_PRED_LAYERS),
            predHidden = metaInt(meta, "pred_hidden", default = DEFAULT_PRED_HIDDEN),
            subsamplingFactor = metaInt(meta, "subsampling_factor", default = DEFAULT_SUBSAMPLING),
            preEncodeCacheFrames = metaInt(meta, "pre_encode_cache_size", default = preEncodeDefault, minValue = 0),
            chunkMelFrames = chunkFrames,
        )
    }

    @Suppress("CyclomaticComplexMethod", "LongParameterList", "MaxLineLength")
    internal fun validateIoNames(
        encInputs: Set<String>,
        encOutputs: Set<String>,
        decInputs: Set<String>,
        decOutputs: Set<String>,
        joinInputs: Set<String>,
        joinOutputs: Set<String>,
    ): NemotronStreamingAsrEngine.ValidatedIoNames {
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
        // Upstream sherpa-onnx exports `cache_last_channel_next_len`; also accept legacy `cache_last_channel_len_next`.
        val encOutCacheLen = req(encOutputs, "encoder cache_last_channel_next_len output") {
            it == "cache_last_channel_next_len" ||
                it.contains("cache_last_channel_len") ||
                (it.contains("cache_last_channel") && it.contains("len"))
        }

        val dec = resolveDecoderIoNames(decInputs, decOutputs)

        val joinInEnc = req(joinInputs, "joiner encoder input") { it.contains("enc") }
        val joinInDec = req(joinInputs, "joiner decoder input") { it.contains("dec") }
        val joinOut = joinOutputs.firstOrNull()
            ?: throw IOException("Nemotron joiner ONNX graph has no outputs")

        return NemotronStreamingAsrEngine.ValidatedIoNames(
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
            decInTargets = dec.inTargets,
            decInLen = dec.inLen,
            decInState0 = dec.inState0,
            decInState1 = dec.inState1,
            decOut = dec.out,
            decOutState0 = dec.outState0,
            decOutState1 = dec.outState1,
            joinInEnc = joinInEnc,
            joinInDec = joinInDec,
            joinOut = joinOut,
        )
    }

    private data class DecoderIoNames(
        val inTargets: String,
        val inLen: String?,
        val inState0: String,
        val inState1: String,
        val out: String,
        val outState0: String,
        val outState1: String,
    )

    /**
     * Resolves RNN-T decoder tensor names across explicit (`input_states_1`/`input_states_2`),
     * sherpa-onnx (`states.1`/`states.2`), and PyTorch-exported (`states.1`/`onnx::Slice_3` and
     * `states`/`162`) schemas while still failing fast when fewer than two state tensors exist.
     */
    private fun resolveDecoderIoNames(decInputs: Set<String>, decOutputs: Set<String>): DecoderIoNames {
        fun req(set: Set<String>, label: String, predicate: (String) -> Boolean): String =
            set.firstOrNull(predicate)
                ?: throw IOException("Nemotron ONNX graph missing required $label (available: $set)")

        val inTargets = req(decInputs, "decoder targets input") { it == "targets" || it == "y" }
        val inLen = decInputs.firstOrNull { it.contains("len") }
        val remainingIn = decInputs.filter { it != inTargets && it != inLen && !it.contains("len") }
        val (inState0, inState1) = pickStatePair(remainingIn, "decoder state", "input", decInputs)

        val out = decOutputs.firstOrNull { it == "outputs" || it == "decoder_out" }
            ?: req(decOutputs, "decoder output") {
                !it.contains("state") && !it.contains("len") && !it.all(Char::isDigit)
            }
        val remainingOut = decOutputs.filter { it != out && !it.contains("len") }
        val (outState0, outState1) = pickStatePair(remainingOut, "decoder next state", "output", decOutputs)

        return DecoderIoNames(
            inTargets = inTargets,
            inLen = inLen,
            inState0 = inState0,
            inState1 = inState1,
            out = out,
            outState0 = outState0,
            outState1 = outState1,
        )
    }

    private fun pickStatePair(
        candidates: List<String>,
        label: String,
        direction: String,
        available: Set<String>,
    ): Pair<String, String> {
        val state0 = candidates.firstOrNull { it.contains("state") && isFirstStateName(it) }
            ?: candidates.firstOrNull { it.contains("state") }
            ?: candidates.firstOrNull()
            ?: throw IOException("Nemotron ONNX graph missing required ${label}0 $direction (available: $available)")
        val state1 = candidates.firstOrNull { it != state0 && it.contains("state") }
            ?: candidates.firstOrNull { it != state0 }
            ?: throw IOException("Nemotron ONNX graph missing required ${label}1 $direction (available: $available)")
        return state0 to state1
    }

    private fun isFirstStateName(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith("_0") ||
            lower.endsWith(".0") ||
            lower.endsWith("state0") ||
            lower.endsWith("_1") ||
            lower.endsWith(".1") ||
            lower.endsWith("_h") ||
            lower == "h"
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "MaxLineLength", "TooGenericExceptionCaught")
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
            val cfg = parseEncoderConfig(meta)
            val promptTable = NemotronStreamingAsrEngine.PromptTable.fromMetadata(meta)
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
                encLayers = cfg.encLayers,
                encDim = cfg.encDim,
                cacheChannelSize = cfg.cacheChannelDim2,
                cacheTimeSize = cfg.cacheTimeDim3,
                predLayers = cfg.predLayers,
                predHidden = cfg.predHidden,
                subsamplingFactor = cfg.subsamplingFactor,
                preEncodeCacheFrames = cfg.preEncodeCacheFrames,
                chunkMelFrames = cfg.chunkMelFrames,
                promptTable = promptTable,
                ioNames = ioNames,
                cacheTimeLayers = cfg.cacheTimeDim1,
                cacheTimeDim = cfg.cacheTimeDim2,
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
