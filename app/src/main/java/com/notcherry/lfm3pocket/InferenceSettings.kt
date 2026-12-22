package com.notcherry.lfm3pocket

/**
 * Automatic inference sizing shared by the session and native inference.
 *
 * There are no user-facing limit settings (Dawid, 2026-12-22: context /
 * threads / response-token knobs were pointless). Context is picked from
 * device RAM, threads from CPU topology, and a response runs until the
 * model finishes, the context fills, or the user taps Stop — so
 * [maxTokens] is the whole context, not a truncation cap. Internal
 * bounded jobs (compaction, ASR, benchmark) still pass their own smaller
 * budgets at their call sites. If allocation fails at the automatic
 * size, native returns an error string and the turn ends with a message,
 * never a crash (see NativeInferenceEngine / ChatSession OOM handling).
 */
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
        require(maxTokens in 1..contextTokens) {
            "Max tokens must be 1..context (a response may fill the context)"
        }
        this.reasoningLevel = reasoningLevel ?: ReasoningLevel.AUTO
        this.gpuBackend = gpuBackend ?: GpuBackend.OFF
        this.gpuOffload = this.gpuBackend.isEnabled()
    }

    fun effectiveReasoningBudget(): Int = reasoningLevel.effectiveBudgetTokens(maxTokens)

    fun summary(): String {
        val response = if (maxTokens >= contextTokens) "Response unlimited" else "Max $maxTokens"
        var base = "Context $contextTokens • Threads $threads • $response" +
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

        /** Automatic context for a device: 8192 from 6 GiB RAM up, else 4096. */
        @JvmStatic
        fun automaticContextTokens(totalRamBytes: Long): Int =
            if (totalRamBytes >= 6L * 1024 * 1024 * 1024) 8_192 else 4_096

        /** Automatic settings: RAM-sized context, topology threads, unlimited response. */
        @JvmStatic
        fun automatic(
            totalRamBytes: Long,
            threads: Int,
            promptLookup: Boolean,
            reasoningLevel: ReasoningLevel?,
            gpuBackend: GpuBackend?,
        ): InferenceSettings {
            val context = automaticContextTokens(totalRamBytes)
            return InferenceSettings(context, threads, context, promptLookup, reasoningLevel, gpuBackend)
        }

        /**
         * Compile-time safe defaults. First-run DataStore init overlays topology-based
         * threads via [InferenceSettingsStore]; do not read sysfs here.
         */
        @JvmField
        val DEFAULT: InferenceSettings = InferenceSettings(
            4_096,
            4,
            4_096,
            false,
            ReasoningLevel.AUTO,
            GpuBackend.OFF,
        )
    }
}
