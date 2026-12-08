package com.notcherry.lfm3pocket;

import java.io.File;

/** Production adapter; native library remains an implementation detail. */
public final class NativeInferenceEngine implements InferenceEngine {
    interface ModelLoader {
        boolean kernelsSupported();
        long loadCpu(String modelPath, String projectorPath);
        long loadWithOptions(String modelPath, String projectorPath, boolean gpuOffload);
        default long loadWithBackend(String modelPath, String projectorPath,
                                     GpuBackend backend, String openClCacheDir) {
            if (backend == GpuBackend.VULKAN) {
                return loadWithOptions(modelPath, projectorPath, true);
            }
            return loadCpu(modelPath, projectorPath);
        }
        default long loadWithBackendAndFd(String modelPath, int modelFd, String projectorPath,
                                          GpuBackend backend, String openClCacheDir) {
            return loadWithBackend(modelPath, projectorPath, backend, openClCacheDir);
        }
    }

    private static final ModelLoader DEFAULT_LOADER = new ModelLoader() {
        @Override public boolean kernelsSupported() {
            return supportsPhoneNativeKernels();
        }
        @Override public long loadCpu(String modelPath, String projectorPath) {
            return NativeBridge.loadModel(modelPath, projectorPath);
        }
        @Override public long loadWithOptions(String modelPath, String projectorPath, boolean gpuOffload) {
            return NativeBridge.loadModelWithOptions(modelPath, projectorPath, gpuOffload);
        }
        @Override public long loadWithBackend(String modelPath, String projectorPath,
                                              GpuBackend backend, String openClCacheDir) {
            return NativeBridge.loadModelWithBackend(
                    modelPath, projectorPath, backend.nativeMode(), openClCacheDir);
        }
        @Override public long loadWithBackendAndFd(String modelPath, int modelFd, String projectorPath,
                                                   GpuBackend backend, String openClCacheDir) {
            return NativeBridge.loadModelWithBackendAndFd(
                    modelPath, modelFd, projectorPath, backend.nativeMode(), openClCacheDir);
        }
    };

    private final ModelLoader loader;
    private final File openClCacheDir;
    private volatile long ownedHandle;
    private volatile InferenceSettings settings = InferenceSettings.DEFAULT;

    public NativeInferenceEngine() {
        this(DEFAULT_LOADER, null);
    }

    public NativeInferenceEngine(File openClCacheDir) {
        this(DEFAULT_LOADER, openClCacheDir);
    }

    NativeInferenceEngine(ModelLoader loader) {
        this(loader, null);
    }

    NativeInferenceEngine(ModelLoader loader, File openClCacheDir) {
        this.loader = loader == null ? DEFAULT_LOADER : loader;
        this.openClCacheDir = openClCacheDir;
    }

    @Override public void configure(InferenceSettings settings) {
        this.settings = settings == null ? InferenceSettings.DEFAULT : settings;
    }

    @Override public long loadModel(String modelPath, String projectorPath) {
        if (!loader.kernelsSupported()) {
            // Refuse when no dynamic CPU backend variant loaded (ADR 0048) so ModelRuntime
            // surfaces a clear backend error instead of a generic RAM/GGUF failure.
            return 0;
        }
        InferenceSettings current = settings;
        final long next;
        if (current.gpuBackend == GpuBackend.OPENCL) {
            String cachePath = ensureOpenClCacheDir();
            next = loader.loadWithBackend(modelPath, projectorPath, GpuBackend.OPENCL, cachePath);
        } else if (current.gpuBackend == GpuBackend.VULKAN) {
            next = loader.loadWithOptions(modelPath, projectorPath, true);
        } else {
            next = loader.loadCpu(modelPath, projectorPath);
        }
        if (next != 0) ownedHandle = next;
        return next;
    }

    @Override public long loadModel(String modelPath, int modelFd, String projectorPath) {
        if (modelFd < 0) {
            return loadModel(modelPath, projectorPath);
        }
        if (!loader.kernelsSupported()) {
            return 0;
        }
        InferenceSettings current = settings;
        String cachePath = current.gpuBackend == GpuBackend.OPENCL ? ensureOpenClCacheDir() : "";
        long next = loader.loadWithBackendAndFd(modelPath, modelFd, projectorPath, current.gpuBackend, cachePath);
        if (next != 0) ownedHandle = next;
        return next;
    }

    private String ensureOpenClCacheDir() {
        if (openClCacheDir == null) return "";
        try {
            if (!openClCacheDir.exists()) {
                // Best-effort creation; OpenCL still runs without disk cache if mkdirs fails.
                openClCacheDir.mkdirs();
            }
            return openClCacheDir.getAbsolutePath();
        } catch (SecurityException ignored) {
            return "";
        }
    }

    @Override public void unloadModel(long handle) {
        NativeBridge.unloadModel(handle);
        if (ownedHandle == handle) ownedHandle = 0;
    }

    @Override public String loadDraftModel(long handle, String draftPath) {
        if (handle == 0L || draftPath == null || draftPath.isEmpty()) return "";
        try {
            String label = NativeBridge.loadDraftModel(handle, draftPath);
            return label == null ? "" : label;
        } catch (Throwable ignored) {
            return "";
        }
    }

    @Override public void unloadDraftModel(long handle) {
        if (handle == 0L) return;
        try {
            NativeBridge.unloadDraftModel(handle);
        } catch (Throwable ignored) {
        }
    }

    /** Drop KV/hybrid session while keeping weights mapped. */
    @Override public void releaseSession(long handle) {
        if (handle != 0) NativeBridge.releaseSession(handle);
    }

    @Override public boolean prewarmPrefix(long handle, String prefix) {
        if (handle == 0 || prefix == null || prefix.isEmpty()) return false;
        try {
            return NativeBridge.prewarmPrefix(handle, prefix, settings);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override public String generate(long handle, String prompt, String mediaPath,
                                     int maxTokens, TokenSink sink) {
        return generateWithMedia(handle, prompt, mediaPath == null ? new String[0] : new String[]{mediaPath},
                maxTokens, sink);
    }

    @Override public String generateWithMedia(long handle, String prompt, String[] mediaPaths,
                                              int maxTokens, TokenSink sink) {
        return generateWithMediaAndGrammar(handle, prompt, mediaPaths, maxTokens, null, null, sink);
    }

    @Override public String generateWithMediaAndGrammar(long handle, String prompt, String[] mediaPaths,
                                                        int maxTokens, String grammar, String grammarTrigger,
                                                        TokenSink sink) {
        InferenceSettings current = settings;
        try {
            return NativeBridge.generateWithMediaSettingsAndGrammar(handle, prompt, mediaPaths,
                    new InferenceSettings(current.contextTokens, current.threads,
                            Math.min(maxTokens, current.maxTokens), current.promptLookup,
                            current.reasoningLevel, current.gpuBackend),
                    grammar, grammarTrigger, new NativeBridge.TokenSink() {
                        @Override public void onToken(String piece) {
                            sink.onToken(piece);
                        }
                        @Override public void onProgress(String stage, int done, int total) {
                            sink.onProgress(stage, done, total);
                        }
                    });
        } catch (OutOfMemoryError error) {
            return "Could not process this image on this phone (out of memory). Try a smaller photo.";
        } catch (Throwable error) {
            String message = error.getMessage();
            return message == null || message.isBlank()
                    ? "Image or media processing failed."
                    : "Image or media processing failed: " + message;
        }
    }

    @Override public String generateSpeech(long handle, String prompt, SpeechOptions options, AudioSink sink) {
        SpeechOptions selected = options == null ? SpeechOptions.DEFAULT : options;
        InferenceSettings current = settings;
        return NativeBridge.generateSpeech(handle, prompt, selected, current,
                new NativeBridge.AudioSink() {
                    @Override public void onAudioFormat(int sampleRateHz, int channelCount, int bitsPerSample) {
                        sink.onAudioFormat(sampleRateHz, channelCount, bitsPerSample);
                    }
                    @Override public void onAudioPcm(byte[] interleavedLittleEndianPcm) {
                        sink.onAudioPcm(interleavedLittleEndianPcm);
                    }
                    @Override public void onAudioComplete() {
                        sink.onAudioComplete();
                    }
                });
    }

    @Override public void stop() {
        long h = ownedHandle;
        if (h != 0) NativeBridge.requestStop(h);
        else NativeBridge.stop();
    }

    @Override public void resetStop() {
        NativeBridge.resetModelStop(ownedHandle);
    }

    @Override public boolean supportsVoiceAudioIn(long handle) {
        return handle != 0L && NativeBridge.modelSupportsAudioIn(handle);
    }

    /**
     * Phone arm64 builds ship dynamic CPU backend variants (android_armv8.6_1 i8mm,
     * android_armv8.2_2 fp16+dotprod, and baseline android_armv8.0_1 NEON fallback) so all
     * arm64-v8a devices — including legacy ARMv8.0-A phones — can load models without SIGILL
     * (see docs/adr/0048-dynamic-arm64-cpu-variants.md). Probes live native backend registration
     * so load failures report an actionable backend error rather than a generic RAM/GGUF error.
     */
    static boolean supportsPhoneNativeKernels() {
        try {
            return supportsPhoneNativeKernels(NativeBridge.nativeBuildInfo());
        } catch (UnsatisfiedLinkError | RuntimeException ignored) {
            return false;
        }
    }

    static boolean supportsPhoneNativeKernels(String nativeBuildInfo) {
        return nativeBuildInfo == null || !nativeBuildInfo.contains("cpu_backend=unavailable");
    }

    static String unsupportedCpuMessage() {
        return "Native CPU inference backend could not be loaded on this device. "
                + "Open Settings \u2192 Diagnostics for native load details.";
    }
}
