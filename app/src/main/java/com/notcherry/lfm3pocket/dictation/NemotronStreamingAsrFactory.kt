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

    /**
     * Parses sherpa-onnx's exported encoder metadata (`window_size`, `chunk_shift`,
     * `cache_last_channel_dim1/2/3`, `cache_last_time_dim1/2/3`, `pred_rnn_layers`,
     * `pred_hidden`, `subsampling_factor`) with safe fallbacks for older key names.
     */
    internal fun parseEncoderConfig(meta: Map<String, String>): EncoderConfig {
        val ch1 = meta["cache_last_channel_dim1"]?.toIntOrNull()?.takeIf { it > 0 }
            ?: meta["num_encoder_layers"]?.toIntOrNull()?.takeIf { it > 0 }
            ?: DEFAULT_ENC_LAYERS
        val ch2 = meta["cache_last_channel_dim2"]?.toIntOrNull()?.takeIf { it > 0 }
            ?: meta["cache_last_channel_size"]?.toIntOrNull()?.takeIf { it > 0 }
            ?: DEFAULT_CACHE_CHANNEL
        val ch3 = meta["cache_last_channel_dim3"]?.toIntOrNull()?.takeIf { it > 0 }
            ?: meta["d_model"]?.toIntOrNull()?.takeIf { it > 0 }
            ?: DEFAULT_ENC_DIM
        val tm1 = meta["cache_last_time_dim1"]?.toIntOrNull()?.takeIf { it > 0 } ?: ch1
        val tm2 = meta["cache_last_time_dim2"]?.toIntOrNull()?.takeIf { it > 0 } ?: ch3
        val tm3 = meta["cache_last_time_dim3"]?.toIntOrNull()?.takeIf { it > 0 }
            ?: meta["cache_last_time_size"]?.toIntOrNull()?.takeIf { it > 0 }
            ?: DEFAULT_CACHE_TIME
        val predLayers = meta["pred_rnn_layers"]?.toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_PRED_LAYERS
        val predHidden = meta["pred_hidden"]?.toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_PRED_HIDDEN
        val subsampling = meta["subsampling_factor"]?.toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_SUBSAMPLING
        val chunkFrames = meta["chunk_shift"]?.toIntOrNull()?.takeIf { it > 0 }
            ?: meta["chunk_size"]?.toIntOrNull()?.takeIf { it > 0 }
            ?: NemotronStreamingAsrEngine.DEFAULT_CHUNK_MEL_FRAMES
        val windowSize = meta["window_size"]?.toIntOrNull()?.takeIf { it >= chunkFrames }
        val preEncode = meta["pre_encode_cache_size"]?.toIntOrNull()?.takeIf { it >= 0 }
            ?: windowSize?.let { it - chunkFrames }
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
            predLayers = predLayers,
            predHidden = predHidden,
            subsamplingFactor = subsampling,
            preEncodeCacheFrames = preEncode,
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
