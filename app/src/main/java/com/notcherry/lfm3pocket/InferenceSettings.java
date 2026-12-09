package com.notcherry.lfm3pocket;

/** Validated resource limits shared by settings, the session and native inference. */
public final class InferenceSettings {
    public static final int MIN_CONTEXT_TOKENS = 512;
    public static final int MAX_CONTEXT_TOKENS = 131072;
    public static final int CONTEXT_STEP_TOKENS = 256;

    /**
     * Compile-time safe defaults. First-run DataStore init overlays topology-based
     * threads via {@link InferenceSettingsStore}; do not read sysfs here.
     */
    public static final InferenceSettings DEFAULT = new InferenceSettings(
            4096, 4, 512, false, ReasoningLevel.AUTO, GpuBackend.OFF);

    public final int contextTokens, threads, maxTokens;
    /** llama.cpp ngram-mod prompt lookup (no draft GGUF). */
    public final boolean promptLookup;
    /** Chain-of-thought (<think>) prompting mode and token budget level. */
    public final ReasoningLevel reasoningLevel;
    /** Opt-in experimental GPU offload backend (ADR 0051 Vulkan, ADR 0052 Adreno OpenCL; default OFF). */
    public final GpuBackend gpuBackend;
    /** Convenience flag: {@code true} whenever {@link #gpuBackend} is not {@link GpuBackend#OFF}. */
    public final boolean gpuOffload;

    public InferenceSettings(int contextTokens, int threads, int maxTokens) {
        this(contextTokens, threads, maxTokens, false, ReasoningLevel.AUTO, GpuBackend.OFF);
    }

    public InferenceSettings(int contextTokens, int threads, int maxTokens, boolean promptLookup) {
        this(contextTokens, threads, maxTokens, promptLookup, ReasoningLevel.AUTO, GpuBackend.OFF);
    }

    public InferenceSettings(int contextTokens, int threads, int maxTokens, boolean promptLookup,
                             ReasoningLevel reasoningLevel) {
        this(contextTokens, threads, maxTokens, promptLookup, reasoningLevel, GpuBackend.OFF);
    }

    public InferenceSettings(int contextTokens, int threads, int maxTokens, boolean promptLookup,
                             ReasoningLevel reasoningLevel, boolean gpuOffload) {
        this(contextTokens, threads, maxTokens, promptLookup, reasoningLevel,
                GpuBackend.fromLegacyToggle(gpuOffload));
    }

    public InferenceSettings(int contextTokens, int threads, int maxTokens, boolean promptLookup,
                             ReasoningLevel reasoningLevel, GpuBackend gpuBackend) {
        if (contextTokens < MIN_CONTEXT_TOKENS || contextTokens > MAX_CONTEXT_TOKENS
                || contextTokens % CONTEXT_STEP_TOKENS != 0)
            throw new IllegalArgumentException("Context must be 512–131072 tokens in steps of 256");
        if (threads < CpuTopology.MIN_THREADS || threads > CpuTopology.MAX_THREADS)
            throw new IllegalArgumentException("Threads must be 1–8");
        if (maxTokens < 1 || maxTokens > 2048 || maxTokens >= contextTokens)
            throw new IllegalArgumentException("Max tokens must be 1–2048 and less than context");
        this.contextTokens = contextTokens;
        this.threads = threads;
        this.maxTokens = maxTokens;
        this.promptLookup = promptLookup;
        this.reasoningLevel = reasoningLevel == null ? ReasoningLevel.AUTO : reasoningLevel;
        this.gpuBackend = gpuBackend == null ? GpuBackend.OFF : gpuBackend;
        this.gpuOffload = this.gpuBackend.isEnabled();
    }

    public int effectiveReasoningBudget() {
        return reasoningLevel.effectiveBudgetTokens(maxTokens);
    }

    public String summary() {
        String base = "Context " + contextTokens + " • Threads " + threads + " • Max " + maxTokens
                + " • Prompt lookup " + (promptLookup ? "on" : "off");
        if (reasoningLevel != ReasoningLevel.AUTO) {
            base = base + " • Reasoning " + reasoningLevel.wireName();
        }
        if (gpuBackend == GpuBackend.OPENCL) {
            return base + " • GPU offload (Adreno OpenCL)";
        }
        return gpuOffload ? base + " • GPU offload on" : base;
    }
}
