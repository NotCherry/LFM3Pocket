package com.notcherry.lfm3pocket

/** Validated resource limits shared by settings, the session and native inference. */
class InferenceSettings(
    @JvmField val contextTokens: Int,
    @JvmField val threads: Int,
    @JvmField val maxTokens: Int,
    /** llama.cpp ngram-mod prompt lookup (no draft GGUF). */
    @JvmField val promptLookup: Boolean,
    reasoningLevel: ReasoningLevel?,
    gpuBackend: GpuBackend?,
) {
    /** Chain-of-thought (`<think>`) prompting mode and token budget level. */
    @JvmField
    val reasoningLevel: ReasoningLevel

    /** Opt-in experimental GPU offload backend (ADR 0051 Vulkan, ADR 0052 Adreno OpenCL; default OFF). */
    @JvmField
    val gpuBackend: GpuBackend

    /** Convenience flag: `true` whenever [gpuBackend] is not [GpuBackend.OFF]. */
    @JvmField
    val gpuOffload: Boolean

    constructor(contextTokens: Int, threads: Int, maxTokens: Int) : this(
        contextTokens,
        threads,
        maxTokens,
        false,
        ReasoningLevel.AUTO,
        GpuBackend.OFF,
    )

    constructor(contextTokens: Int, threads: Int, maxTokens: Int, promptLookup: Boolean) : this(
        contextTokens,
        threads,
        maxTokens,
        promptLookup,
        ReasoningLevel.AUTO,
        GpuBackend.OFF,
    )

    constructor(
        contextTokens: Int,
        threads: Int,
        maxTokens: Int,
        promptLookup: Boolean,
        reasoningLevel: ReasoningLevel?,
    ) : this(
        contextTokens,
        threads,
        maxTokens,
        promptLookup,
        reasoningLevel,
        GpuBackend.OFF,
    )

    constructor(
        contextTokens: Int,
        threads: Int,
        maxTokens: Int,
        promptLookup: Boolean,
        reasoningLevel: ReasoningLevel?,
        gpuOffload: Boolean,
    ) : this(
        contextTokens,
        threads,
        maxTokens,
        promptLookup,
        reasoningLevel,
        GpuBackend.fromLegacyToggle(gpuOffload),
    )

    init {
        require(
            contextTokens in MIN_CONTEXT_TOKENS..MAX_CONTEXT_TOKENS &&
                contextTokens % CONTEXT_STEP_TOKENS == 0,
        ) { "Context must be 512–131072 tokens in steps of 256" }
        require(threads in CpuTopology.MIN_THREADS..CpuTopology.MAX_THREADS) {
            "Threads must be 1–8"
        }
        require(maxTokens in 1..MAX_OUTPUT_TOKENS && maxTokens < contextTokens) {
            "Max tokens must be 1–2048 and less than context"
        }
        this.reasoningLevel = reasoningLevel ?: ReasoningLevel.AUTO
        this.gpuBackend = gpuBackend ?: GpuBackend.OFF
        this.gpuOffload = this.gpuBackend.isEnabled()
    }

    fun effectiveReasoningBudget(): Int = reasoningLevel.effectiveBudgetTokens(maxTokens)

    fun summary(): String {
        var base = "Context $contextTokens • Threads $threads • Max $maxTokens" +
            " • Prompt lookup ${if (promptLookup) "on" else "off"}"
        if (reasoningLevel != ReasoningLevel.AUTO) {
            base += " • Reasoning ${reasoningLevel.wireName()}"
        }
        return when {
            gpuBackend == GpuBackend.OPENCL -> "$base • GPU offload (Adreno OpenCL)"
            gpuOffload -> "$base • GPU offload on"
            else -> base
        }
    }

    companion object {
        const val MIN_CONTEXT_TOKENS = 512
        const val MAX_CONTEXT_TOKENS = 131_072
        const val CONTEXT_STEP_TOKENS = 256
        private const val MAX_OUTPUT_TOKENS = 2_048

        /**
         * Compile-time safe defaults. First-run DataStore init overlays topology-based
         * threads via [InferenceSettingsStore]; do not read sysfs here.
         */
        @JvmField
        val DEFAULT: InferenceSettings = InferenceSettings(
            4_096,
            4,
            512,
            false,
            ReasoningLevel.AUTO,
            GpuBackend.OFF,
        )
    }
}
