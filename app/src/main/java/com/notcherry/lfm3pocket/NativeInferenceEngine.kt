package com.notcherry.lfm3pocket

import java.io.File

/** Production adapter; native library remains an implementation detail. */
@Suppress("TooManyFunctions") // Mechanical conversion; preserves the Java surface.
class NativeInferenceEngine internal constructor(
    loader: ModelLoader?,
    openClCacheDir: File?,
) : InferenceEngine {
    internal interface ModelLoader {
        fun kernelsSupported(): Boolean

        fun loadCpu(modelPath: String?, projectorPath: String?): Long

        fun loadWithOptions(modelPath: String?, projectorPath: String?, gpuOffload: Boolean): Long

        fun loadWithBackend(
            modelPath: String?,
            projectorPath: String?,
            backend: GpuBackend?,
            openClCacheDir: String?,
        ): Long {
            if (backend == GpuBackend.VULKAN) {
                return loadWithOptions(modelPath, projectorPath, true)
            }
            return loadCpu(modelPath, projectorPath)
        }

        fun loadWithBackendAndFd(
            modelPath: String?,
            modelFd: Int,
            projectorPath: String?,
            backend: GpuBackend?,
            openClCacheDir: String?,
        ): Long = loadWithBackend(modelPath, projectorPath, backend, openClCacheDir)
    }

    private val loader: ModelLoader = loader ?: DEFAULT_LOADER
    private val openClCacheDir: File? = openClCacheDir

    @Volatile
    private var ownedHandle: Long = 0L

    @Volatile
    private var settings: InferenceSettings = InferenceSettings.DEFAULT

    constructor() : this(DEFAULT_LOADER, null)

    constructor(openClCacheDir: File?) : this(DEFAULT_LOADER, openClCacheDir)

    internal constructor(loader: ModelLoader?) : this(loader, null)

    override fun configure(settings: InferenceSettings?) {
        this.settings = settings ?: InferenceSettings.DEFAULT
    }

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    override fun loadModel(modelPath: String?, projectorPath: String?): Long {
        if (!loader.kernelsSupported()) {
            // Refuse when no dynamic CPU backend variant loaded (ADR 0048) so ModelRuntime
            // surfaces a clear backend error instead of a generic RAM/GGUF failure.
            return 0L
        }
        val current = settings
        val next: Long
        if (current.gpuBackend == GpuBackend.OPENCL) {
            val cachePath = ensureOpenClCacheDir()
            next = loader.loadWithBackend(modelPath, projectorPath, GpuBackend.OPENCL, cachePath)
        } else if (current.gpuBackend == GpuBackend.VULKAN) {
            next = loader.loadWithOptions(modelPath, projectorPath, true)
        } else {
            next = loader.loadCpu(modelPath, projectorPath)
        }
        if (next != 0L) ownedHandle = next
        return next
    }

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    override fun loadModel(modelPath: String?, modelFd: Int, projectorPath: String?): Long {
        if (modelFd < 0) {
            return loadModel(modelPath, projectorPath)
        }
        if (!loader.kernelsSupported()) {
            return 0L
        }
        val current = settings
        val cachePath = if (current.gpuBackend == GpuBackend.OPENCL) ensureOpenClCacheDir() else ""
        val next = loader.loadWithBackendAndFd(
            modelPath,
            modelFd,
            projectorPath,
            current.gpuBackend,
            cachePath,
        )
        if (next != 0L) ownedHandle = next
        return next
    }

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    private fun ensureOpenClCacheDir(): String {
        val dir = openClCacheDir ?: return ""
        return try {
            if (!dir.exists()) {
                // Best-effort creation; OpenCL still runs without disk cache if mkdirs fails.
                dir.mkdirs()
            }
            dir.absolutePath
        } catch (_: SecurityException) {
            ""
        }
    }

    override fun unloadModel(handle: Long) {
        NativeBridge.unloadModel(handle)
        if (ownedHandle == handle) ownedHandle = 0L
    }

    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    // Mechanical conversion; preserves Java guard returns and catch.
    override fun loadDraftModel(handle: Long, draftPath: String?): String {
        if (handle == 0L || draftPath == null || draftPath.isEmpty()) return ""
        return try {
            val label: String? = NativeBridge.loadDraftModel(handle, draftPath)
            label ?: ""
        } catch (_: Throwable) {
            ""
        }
    }

    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    override fun unloadDraftModel(handle: Long) {
        if (handle == 0L) return
        try {
            NativeBridge.unloadDraftModel(handle)
        } catch (_: Throwable) {
            // Mechanical conversion; Java swallowed this failure.
        }
    }

    /** Drop KV/hybrid session while keeping weights mapped. */
    override fun releaseSession(handle: Long) {
        if (handle != 0L) NativeBridge.releaseSession(handle)
    }

    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    // Mechanical conversion; preserves Java guard returns and catch.
    override fun prewarmPrefix(handle: Long, prefix: String?): Boolean {
        if (handle == 0L || prefix == null || prefix.isEmpty()) return false
        return try {
            NativeBridge.prewarmPrefix(handle, prefix, settings)
        } catch (_: Throwable) {
            false
        }
    }

    override fun generate(
        handle: Long,
        prompt: String?,
        mediaPath: String?,
        maxTokens: Int,
        sink: InferenceEngine.TokenSink?,
    ): String? = generateWithMedia(
        handle,
        prompt,
        if (mediaPath == null) emptyArray<String?>() else arrayOf<String?>(mediaPath),
        maxTokens,
        sink,
    )

    override fun generateWithMedia(
        handle: Long,
        prompt: String?,
        mediaPaths: Array<String?>?,
        maxTokens: Int,
        sink: InferenceEngine.TokenSink?,
    ): String? =
        generateWithMediaAndGrammar(handle, prompt, mediaPaths, maxTokens, null, null, sink)

    @Suppress("LongParameterList", "ReturnCount", "TooGenericExceptionCaught")
    // Mechanical conversion; preserves Java signature, guard returns and catch.
    override fun generateWithMediaAndGrammar(
        handle: Long,
        prompt: String?,
        mediaPaths: Array<String?>?,
        maxTokens: Int,
        grammar: String?,
        grammarTrigger: String?,
        sink: InferenceEngine.TokenSink?,
    ): String? {
        val current = settings
        return try {
            NativeBridge.generateWithMediaSettingsAndGrammar(
                handle,
                prompt,
                mediaPaths,
                InferenceSettings(
                    current.contextTokens,
                    current.threads,
                    minOf(maxTokens, current.maxTokens),
                    current.promptLookup,
                    current.reasoningLevel,
                    current.gpuBackend,
                ),
                grammar,
                grammarTrigger,
                object : NativeBridge.TokenSink {
                    override fun onToken(piece: String?) {
                        // Java dereferenced sink here, so a null sink threw
                        // NullPointerException from inside the callback; keep that.
                        (sink ?: throw NullPointerException()).onToken(piece)
                    }

                    override fun onProgress(stage: String?, done: Int, total: Int) {
                        (sink ?: throw NullPointerException()).onProgress(stage, done, total)
                    }
                },
            )
        } catch (_: OutOfMemoryError) {
            // Graceful OOM: the turn ends with this message, busy state
            // clears in ChatSession, the app does not crash.
            "Ran out of memory while generating. Close other apps or use a " +
                "smaller model, then try again. Your chat is saved."
        } catch (error: Throwable) {
            val message = error.message
            // Java String.isBlank() uses Character.isWhitespace; Kotlin isBlank() also
            // counts space separators (e.g. U+00A0), so spell out the Java semantics.
            if (message == null || message.all { Character.isWhitespace(it) }) {
                "Image or media processing failed."
            } else {
                "Image or media processing failed: $message"
            }
        }
    }

    override fun generateSpeech(
        handle: Long,
        prompt: String?,
        options: SpeechOptions?,
        sink: InferenceEngine.AudioSink?,
    ): String? {
        val selected = options ?: SpeechOptions.DEFAULT
        val current = settings
        return NativeBridge.generateSpeech(
            handle,
            prompt,
            selected,
            current,
            object : NativeBridge.AudioSink {
                override fun onAudioFormat(
                    sampleRateHz: Int,
                    channelCount: Int,
                    bitsPerSample: Int,
                ) {
                    // Java dereferenced sink here, so a null sink threw
                    // NullPointerException from inside the callback; keep that.
                    (sink ?: throw NullPointerException())
                        .onAudioFormat(sampleRateHz, channelCount, bitsPerSample)
                }

                override fun onAudioPcm(interleavedLittleEndianPcm: ByteArray?) {
                    (sink ?: throw NullPointerException()).onAudioPcm(interleavedLittleEndianPcm)
                }

                override fun onAudioComplete() {
                    (sink ?: throw NullPointerException()).onAudioComplete()
                }
            },
        )
    }

    override fun stop() {
        val h = ownedHandle
        if (h != 0L) {
            NativeBridge.requestStop(h)
        } else {
            NativeBridge.stop()
        }
    }

    override fun resetStop() {
        NativeBridge.resetModelStop(ownedHandle)
    }

    override fun supportsVoiceAudioIn(handle: Long): Boolean =
        handle != 0L && NativeBridge.modelSupportsAudioIn(handle)

    companion object {
        private val DEFAULT_LOADER: ModelLoader = object : ModelLoader {
            override fun kernelsSupported(): Boolean = supportsPhoneNativeKernels()

            override fun loadCpu(modelPath: String?, projectorPath: String?): Long =
                NativeBridge.loadModel(modelPath, projectorPath)

            override fun loadWithOptions(
                modelPath: String?,
                projectorPath: String?,
                gpuOffload: Boolean,
            ): Long = NativeBridge.loadModelWithOptions(modelPath, projectorPath, gpuOffload)

            override fun loadWithBackend(
                modelPath: String?,
                projectorPath: String?,
                backend: GpuBackend?,
                openClCacheDir: String?,
            ): Long = NativeBridge.loadModelWithBackend(
                modelPath,
                projectorPath,
                // Java dereferenced backend here (NullPointerException on null); keep that.
                (backend ?: throw NullPointerException()).nativeMode(),
                openClCacheDir,
            )

            override fun loadWithBackendAndFd(
                modelPath: String?,
                modelFd: Int,
                projectorPath: String?,
                backend: GpuBackend?,
                openClCacheDir: String?,
            ): Long = NativeBridge.loadModelWithBackendAndFd(
                modelPath,
                modelFd,
                projectorPath,
                (backend ?: throw NullPointerException()).nativeMode(),
                openClCacheDir,
            )
        }

        /**
         * Phone arm64 builds ship dynamic CPU backend variants (android_armv8.6_1 i8mm,
         * android_armv8.2_2 fp16+dotprod, and baseline android_armv8.0_1 NEON fallback) so all
         * arm64-v8a devices — including legacy ARMv8.0-A phones — can load models without
         * SIGILL
         * (see docs/adr/0048-dynamic-arm64-cpu-variants.md). Probes live native backend
         * registration so load failures report an actionable backend error rather than a generic
         * RAM/GGUF error.
         */
        @JvmStatic
        @JvmName("supportsPhoneNativeKernels")
        internal fun supportsPhoneNativeKernels(): Boolean = try {
            supportsPhoneNativeKernels(NativeBridge.nativeBuildInfo())
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: RuntimeException) {
            false
        }

        @JvmStatic
        @JvmName("supportsPhoneNativeKernels")
        internal fun supportsPhoneNativeKernels(nativeBuildInfo: String?): Boolean =
            nativeBuildInfo == null || !nativeBuildInfo.contains("cpu_backend=unavailable")

        @JvmStatic
        @JvmName("unsupportedCpuMessage")
        internal fun unsupportedCpuMessage(): String =
            "Native CPU inference backend could not be loaded on this device. " +
                "Open Settings → Diagnostics for native load details."
    }
}
