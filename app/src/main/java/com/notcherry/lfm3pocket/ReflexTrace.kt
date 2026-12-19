package com.notcherry.lfm3pocket

import kotlinx.serialization.Serializable

/**
 * Reflex Compiler data model (flagship tiny-model program, 2026-12-18).
 *
 * A reflex is a micro-policy compiled from repeated, user-approved tool traces.
 * It never executes anything by itself: in shadow mode it only predicts, and
 * when installed its proposals still go through [ToolCoordinator] as model
 * proposals, so Approve/Reject is never bypassed. Anything outside the
 * compiled pattern is an exception and wakes the big model.
 */
@Serializable
enum class ReflexDecision { APPROVED, REJECTED, AUTO_SAFE, FAILED }

/** One observed tool step. Argument values stay on-device; long text is never stored. */
@Serializable
data class ReflexEvent(
    val sessionId: String,
    val tool: String,
    val arguments: Map<String, String> = emptyMap(),
    val decision: ReflexDecision,
    val confirmRisk: Boolean = false,
    val timestampMs: Long = 0L,
) {
    val succeeded: Boolean
        get() = decision == ReflexDecision.APPROVED || decision == ReflexDecision.AUTO_SAFE
}

/** One compiled step: constant arguments are pinned, varying ones become slots. */
@Serializable
data class ReflexStep(
    val tool: String,
    val constants: Map<String, String> = emptyMap(),
    val slots: List<String> = emptyList(),
    val confirmRisk: Boolean = false,
)

@Serializable
enum class ReflexState { CANDIDATE, SHADOW, INSTALLED, ROLLED_BACK }

/**
 * A compiled reflex with its evidence card: held-out accuracy, risk, size and
 * provenance. The user installs or rolls back explicitly; nothing auto-installs.
 */
@Serializable
data class ReflexPolicy(
    val id: String,
    val steps: List<ReflexStep>,
    val support: Int,
    val heldOutTotal: Int,
    val heldOutCorrect: Int,
    val rejectionRate: Double,
    val sizeBytes: Int,
    val state: ReflexState = ReflexState.CANDIDATE,
    val version: Int = 1,
    val shadowAgreements: Int = 0,
    val shadowDisagreements: Int = 0,
    val createdAtMs: Long = 0L,
) {
    val heldOutAccuracy: Double
        get() = if (heldOutTotal == 0) 0.0 else heldOutCorrect.toDouble() / heldOutTotal

    /** Fraction of steps that require explicit user confirmation. */
    val confirmShare: Double
        get() = if (steps.isEmpty()) 0.0 else steps.count { it.confirmRisk }.toDouble() / steps.size

    /** Combined risk shown on the card: confirmations and historical rejections. */
    val riskScore: Double
        get() = (confirmShare + rejectionRate) / 2.0

    val shadowAccuracy: Double?
        get() {
            val total = shadowAgreements + shadowDisagreements
            return if (total == 0) null else shadowAgreements.toDouble() / total
        }

    val label: String
        get() = steps.joinToString(" → ") { it.tool }
}

/** Progress toward the first candidate: best repeated sequence vs. the bar. */
data class ReflexProgress(
    val repeated: Int,
    val required: Int,
) {
    val candidateReady: Boolean
        get() = repeated >= required
}

/** Result of one shadow-mode prediction against what actually happened next. */
data class ShadowVerdict(
    val predictedTool: String?,
    val actualTool: String,
    val agreed: Boolean,
    val exception: Boolean,
)
