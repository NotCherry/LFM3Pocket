package com.notcherry.lfm3pocket

import java.util.Locale

/**
 * Controls chain-of-thought (`<think>...</think>`) prompting and native reasoning token
 * budgets for thinking-capable models such as Liquid AI LFM3-1.7B and LFM3-VL-2B.
 */
enum class ReasoningLevel(
    private val wire: String,
    private val nominalBudget: Int,
) {
    /** Leave the assistant turn open (`<|im_start|>assistant\n`) and let the model decide. */
    AUTO("auto", -1),

    /** Prefill an empty `<think></think>` block to skip chain-of-thought and answer directly. */
    OFF("off", 0),

    /** Enable thinking with a compact reasoning budget. */
    LOW("low", 192),

    /** Enable thinking with a balanced reasoning budget. */
    MEDIUM("medium", 512),

    /** Enable thinking with a deep reasoning budget. */
    HIGH("high", 1536),
    ;

    fun wireName(): String = wire

    fun nominalBudgetTokens(): Int = nominalBudget

    /** Prefix appended immediately after `<|im_start|>assistant\n` in the chat prompt. */
    fun promptPrefix(): String =
        when {
            this == OFF -> "<think></think>"
            prefillsOpenThink() -> "<think>\n"
            else -> ""
        }

    /** True when the prompt itself opens `<think>` before generation starts. */
    fun prefillsOpenThink(): Boolean = this == LOW || this == MEDIUM || this == HIGH

    /**
     * Effective reasoning token budget for native generation (`-1` unlimited, `0` off,
     * `> 0` cap before closing `</think>`). Clamps below `maxTokens` so the model
     * always retains room to emit a final answer.
     */
    fun effectiveBudgetTokens(maxTokens: Int): Int =
        when {
            this == AUTO -> -1
            this == OFF -> 0
            maxTokens < MIN_BUDGET_MAX_TOKENS -> -1
            else -> clampBudget(maxTokens)
        }

    private fun clampBudget(maxTokens: Int): Int {
        val (reserve, floor) = when (this) {
            LOW -> maxOf(64, maxTokens / 4) to 32
            MEDIUM -> minOf(256, maxOf(96, maxTokens / 4)) to 64
            else -> minOf(256, maxOf(96, maxTokens / 5)) to 96
        }
        val available = maxOf(floor, maxTokens - reserve)
        return minOf(nominalBudget, available)
    }

    companion object {
        private const val MIN_BUDGET_MAX_TOKENS = 64

        @JvmStatic
        fun fromWire(raw: String?): ReasoningLevel {
            val normalized = raw?.trim { it <= ' ' }?.lowercase(Locale.US) ?: return AUTO
            return entries.firstOrNull { it.wire == normalized } ?: AUTO
        }
    }
}
