package com.notcherry.lfm3pocket;

public final class NativeBridge {
    static {
        System.loadLibrary("lfm3pocket");
    }

    private NativeBridge() {}

    public interface TokenSink {
        void onToken(String piece);
        default void onProgress(String stage, int done, int total) {}
    }

    public interface AudioSink {
        void onAudioFormat(int sampleRateHz, int channelCount, int bitsPerSample);
        void onAudioPcm(byte[] interleavedLittleEndianPcm);
        void onAudioComplete();
    }

    /** {@code true} when this APK was built with the opt-in Vulkan backend plugin (ADR 0051). */
    public static native boolean isVulkanBuildEnabled();
    /** {@code true} when this APK was built with the opt-in Adreno OpenCL backend plugin (ADR 0052). */
    public static native boolean isOpenClBuildEnabled();
    public static native long loadModel(String privatePath, String privateMmprojPath);
    /** Opt-in GPU offload model load (ADR 0051); falls back cleanly to CPU when unavailable. */
    public static native long loadModelWithOptions(String privatePath, String privateMmprojPath,
                                                   boolean gpuOffload);
    /**
     * Opt-in GPU offload model load selecting an explicit backend mode ({@link GpuBackend#nativeMode()})
     * and optional OpenCL kernel cache directory (ADR 0051 / ADR 0052).
     */
    public static native long loadModelWithBackend(String privatePath, String privateMmprojPath,
                                                   int gpuBackendMode, String openClCacheDir);
    /**
     * Load model via an already-open readable fd ({@code modelFd >= 0}) when present so
     * SAF {@code /proc/self/fd/N} paths never need to be reopened across FUSE/SELinux boundaries.
     */
    public static native long loadModelWithBackendAndFd(String privatePath, int modelFd,
                                                        String privateMmprojPath,
                                                        int gpuBackendMode, String openClCacheDir);
    /** Attach an optional lossless speculative draft GGUF (DSpark / DFlash / Draft-Simple). Returns label or "". */
    public static native String loadDraftModel(long handle, String draftPath);
    /** Detach any active speculative draft GGUF and revert to zero-RAM Adaptive Suffix. */
    public static native void unloadDraftModel(long handle);
    /** {@code true} when the loaded projector exposes an audio input path ({@code mtmd_support_audio}). */
    public static native boolean modelSupportsAudioIn(long handle);
    public static native void unloadModel(long handle);
    /** Drop the persistent text KV/hybrid session; weights stay loaded. */
    public static native void releaseSession(long handle);
    /** Compile-time + runtime build summary for Settings / diagnostics copy. */
    public static native String nativeBuildInfo();
    /**
     * llama-bench style prompt-processing (pp) and text-generation (tg) tok/s.
     * Returns a multi-line English report, or an error string.
     */
    public static native String runBenchmarkUtf8(long handle, int ppTokens, int tgTokens,
                                                 int contextTokens, int threads);

    public static String generate(long handle, String prompt, String mediaPath,
                                  int maxTokens, TokenSink sink) {
        return generateWithMedia(handle, prompt, mediaPath == null ? new String[0] : new String[]{mediaPath},
                maxTokens, sink);
    }

    /** Legacy overload — prefer {@link #generateWithMediaAndSettings}. */
    public static String generateWithMedia(long handle, String prompt, String[] mediaPaths,
                                           int maxTokens, TokenSink sink) {
        return generateWithMediaAndSettings(handle, prompt, mediaPaths, InferenceSettings.DEFAULT, sink);
    }

    public static String generateWithSettings(long handle, String prompt, String mediaPath,
                                              InferenceSettings settings, TokenSink sink) {
        return generateWithMediaAndSettings(handle, prompt,
                mediaPath == null ? new String[0] : new String[]{mediaPath}, settings, sink);
    }

    public static String generateWithMediaAndSettings(long handle, String prompt, String[] mediaPaths,
                                                      InferenceSettings settings, TokenSink sink) {
        return generateWithMediaSettingsAndGrammar(handle, prompt, mediaPaths, settings, null, null, sink);
    }

    public static String generateWithMediaSettingsAndGrammar(long handle, String prompt, String[] mediaPaths,
                                                             InferenceSettings settings, String grammar,
                                                             String grammarTrigger, TokenSink sink) {
        if (prompt == null || sink == null) return "Missing prompt or callback";
        InferenceSettings limits = settings == null ? InferenceSettings.DEFAULT : settings;
        byte[] encoded = PromptEncoding.encode(prompt);
        int reasoningBudget = limits.effectiveReasoningBudget();
        boolean thinkingPrefilled = limits.reasoningLevel.prefillsOpenThink();
        if (grammar == null || grammar.isEmpty() || grammarTrigger == null || grammarTrigger.isEmpty()) {
            return generateUtf8(handle, encoded, mediaPaths, limits.maxTokens,
                    limits.contextTokens, limits.threads, limits.promptLookup,
                    reasoningBudget, thinkingPrefilled, sink);
        }
        return generateWithGrammarUtf8(handle, encoded, mediaPaths, limits.maxTokens,
                limits.contextTokens, limits.threads, limits.promptLookup,
                reasoningBudget, thinkingPrefilled, grammar, grammarTrigger, sink);
    }

    public static String generateSpeech(long handle, String prompt, SpeechOptions options, AudioSink sink) {
        return generateSpeech(handle, prompt, options, InferenceSettings.DEFAULT, sink);
    }

    public static String generateSpeech(long handle, String prompt, SpeechOptions options,
                                        InferenceSettings settings, AudioSink sink) {
        if (prompt == null || sink == null) return "Missing prompt or audio callback";
        SpeechOptions selected = options == null ? SpeechOptions.DEFAULT : options;
        InferenceSettings limits = settings == null ? InferenceSettings.DEFAULT : settings;
        return generateSpeechUtf8(handle, PromptEncoding.encode(prompt), selected.language, selected.voice,
                selected.maxFrames, limits.contextTokens, limits.threads, sink);
    }

    public static String runBenchmark(long handle, InferenceSettings settings) {
        InferenceSettings limits = settings == null ? InferenceSettings.DEFAULT : settings;
        int pp = Math.min(512, Math.max(64, limits.contextTokens / 8));
        int tg = Math.min(128, Math.max(16, limits.maxTokens / 4));
        if (pp + tg + 8 >= limits.contextTokens) {
            pp = Math.max(64, limits.contextTokens / 4);
            tg = Math.max(16, Math.min(64, limits.contextTokens / 8));
        }
        return runBenchmarkUtf8(handle, pp, tg, limits.contextTokens, limits.threads);
    }

    public static boolean prewarmPrefix(long handle, String prefix, InferenceSettings settings) {
        if (handle == 0L || prefix == null || prefix.isEmpty()) return false;
        InferenceSettings limits = settings == null ? InferenceSettings.DEFAULT : settings;
        return prewarmPrefixUtf8(handle, PromptEncoding.encode(prefix),
                limits.contextTokens, limits.threads, limits.promptLookup);
    }

    private static native boolean prewarmPrefixUtf8(long handle, byte[] prefix,
                                                    int contextTokens, int threads,
                                                    boolean promptLookup);
    private static native String generateUtf8(long handle, byte[] prompt, String[] mediaPaths,
                                               int maxTokens, int contextTokens, int threads,
                                               boolean promptLookup, int reasoningBudget,
                                               boolean thinkingPrefilled, TokenSink sink);
    private static native String generateWithGrammarUtf8(long handle, byte[] prompt, String[] mediaPaths,
                                                         int maxTokens, int contextTokens, int threads,
                                                         boolean promptLookup, int reasoningBudget,
                                                         boolean thinkingPrefilled, String grammar,
                                                         String grammarTrigger, TokenSink sink);
    private static native String generateSpeechUtf8(long handle, byte[] prompt, String language, String voice,
                                                    int maxFrames, int contextTokens, int threads, AudioSink sink);
    public static native void requestStop(long handle);
    public static native void resetModelStop(long handle);
    public static native void stop();
    public static native void resetStop();
}
