package com.notcherry.lfm3pocket

/**
 * App-facing model contract. Test implementations require no GGUF or JNI.
 * All implementations must deliver stream callbacks in token order.
 */
@Suppress("TooManyFunctions")
interface InferenceEngine {
    fun interface TokenSink {
        fun onToken(piece: String?)
        fun onProgress(stage: String?, done: Int, total: Int) {
            // Optional progress callback.
        }
    }

    /** Receives local model-generated PCM speech. Format is announced once before the first PCM chunk. */
    interface AudioSink {
        fun onAudioFormat(sampleRateHz: Int, channelCount: Int, bitsPerSample: Int)
        fun onAudioPcm(interleavedLittleEndianPcm: ByteArray?)
        fun onAudioComplete() {
            // Optional completion callback.
        }
    }

    fun configure(settings: InferenceSettings?) {
        // Optional configuration hook.
    }

    fun loadModel(modelPath: String?, projectorPath: String?): Long

    /** FD-aware overload; `modelFd >= 0` avoids path reopen of `/proc/self/fd/N`. */
    fun loadModel(modelPath: String?, modelFd: Int, projectorPath: String?): Long =
        loadModel(modelPath, projectorPath)

    fun unloadModel(handle: Long)

    /** Attach an optional lossless speculative draft GGUF (DSpark / DFlash / Draft-Simple). Returns label or "". */
    fun loadDraftModel(handle: Long, draftPath: String?): String? = ""

    /** Detach any active speculative draft GGUF. */
    fun unloadDraftModel(handle: Long) {
        // Optional draft teardown.
    }

    /** Drop any cached KV/hybrid decode session while keeping model weights loaded. */
    fun releaseSession(handle: Long) {
        // Optional session release.
    }

    /**
     * Pre-evaluates a static prompt prefix (e.g. system prompt + core tools) into the persistent
     * KV/hybrid session while idle so Turn 1 hits a warm KV cache. Returns `true` if warmed.
     */
    fun prewarmPrefix(handle: Long, prefix: String?): Boolean = false

    fun generate(handle: Long, prompt: String?, mediaPath: String?, maxTokens: Int, sink: TokenSink?): String?

    /**
     * Generates with media in prompt-marker order. Each path must correspond to one `<__media__>` marker.
     * Adapters that support only one attachment fail clearly when more than one path is supplied.
     */
    fun generateWithMedia(
        handle: Long,
        prompt: String?,
        mediaPaths: Array<String?>?,
        maxTokens: Int,
        sink: TokenSink?,
    ): String? =
        when {
            mediaPaths == null || mediaPaths.isEmpty() -> generate(handle, prompt, null, maxTokens, sink)
            mediaPaths.size > 1 -> "This inference engine does not support multiple media attachments"
            else -> generate(handle, prompt, mediaPaths[0], maxTokens, sink)
        }

    /**
     * Generates with an optional lazy GBNF grammar triggered by [grammarTrigger] (e.g.
     * LFM3 `<tool_call>`). Adapters without native grammar support ignore the grammar cleanly.
     */
    @Suppress("LongParameterList")
    fun generateWithMediaAndGrammar(
        handle: Long,
        prompt: String?,
        mediaPaths: Array<String?>?,
        maxTokens: Int,
        grammar: String?,
        grammarTrigger: String?,
        sink: TokenSink?,
    ): String? = generateWithMedia(handle, prompt, mediaPaths, maxTokens, sink)

    /**
     * Generates spoken audio for [prompt] through the local Omni/llama.cpp speech path.
     * Default adapters reject clearly; production JNI fails when the loaded projector has no audio generator.
     */
    fun generateSpeech(handle: Long, prompt: String?, options: SpeechOptions?, sink: AudioSink?): String? =
        "Speech generation is not available"

    /** Whether this loaded pair can ingest microphone WAV for voice actions (not just any mmproj). */
    fun supportsVoiceAudioIn(handle: Long): Boolean = false

    fun stop()

    fun resetStop()
}
