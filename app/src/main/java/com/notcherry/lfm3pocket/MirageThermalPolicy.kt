@file:Suppress(
    "ReturnCount", "LoopWithTooManyJumpStatements", "LongParameterList",
)
package com.notcherry.lfm3pocket

/**
 * Thermal duty-cycle policy for Mirage perception (issue #583 PR5).
 *
 * Pure logic over the label [DeviceResourceMonitor] already produces (and
 * the raw `PowerManager` status codes, mirrored here so this file stays
 * Android-free and JVM-testable). Perception is the expensive part of camera
 * chat — preview and composer stay up at every level; only the describe
 * pass is throttled, then paused. A user turn always wins over perception
 * regardless of this policy (lane priority lives in [MiragePerceptionLoop]).
 *
 * Ladder: none/light run at the normal keyframe cadence, moderate stretches
 * the interval, severe and above pause perception. [ThermalDutyGate] adds
 * hysteresis on top: once paused for heat, perception resumes only after
 * the device has read moderate-or-below continuously for a cooldown, so a
 * status flapping around severe cannot restart describe bursts.
 */
enum class ThermalLevel {
    NONE,
    LIGHT,
    MODERATE,
    SEVERE,
    CRITICAL,
    EMERGENCY,
    SHUTDOWN,
    UNKNOWN,
    ;

    companion object {
        /** Label from [DeviceResourceMonitor]; anything unrecognised is UNKNOWN. */
        fun fromLabel(label: String?): ThermalLevel =
            when (label?.trim()?.lowercase()) {
                "none" -> NONE
                "light" -> LIGHT
                "moderate" -> MODERATE
                "severe" -> SEVERE
                "critical" -> CRITICAL
                "emergency" -> EMERGENCY
                "shutdown" -> SHUTDOWN
                else -> UNKNOWN
            }

        /** Mirrors `PowerManager.THERMAL_STATUS_*` (API 29+): 0 none .. 6 shutdown. */
        fun fromStatusCode(code: Int): ThermalLevel =
            when (code) {
                0 -> NONE
                1 -> LIGHT
                2 -> MODERATE
                3 -> SEVERE
                4 -> CRITICAL
                5 -> EMERGENCY
                6 -> SHUTDOWN
                else -> UNKNOWN
            }
    }
}

data class ThermalDecision(
    val allowPerception: Boolean,
    /** Minimum gap between describe passes at this level; 0 = no extra gap. */
    val minIntervalMs: Long,
    /** True when the session should tell the user perception is heat-paused. */
    val heatPaused: Boolean,
    val level: ThermalLevel,
)

object MirageThermalPolicy {
    const val LIGHT_MIN_INTERVAL_MS: Long = 2_000L
    const val MODERATE_MIN_INTERVAL_MS: Long = 5_000L

    /**
     * UNKNOWN (pre-API-29 devices, restricted reads) is treated as light:
     * perception still works, just not at full cadence, rather than being
     * disabled outright on hardware that cannot report temperature.
     */
    fun decisionFor(level: ThermalLevel): ThermalDecision =
        when (level) {
            ThermalLevel.NONE -> ThermalDecision(true, 0L, false, level)
            ThermalLevel.LIGHT, ThermalLevel.UNKNOWN ->
                ThermalDecision(true, LIGHT_MIN_INTERVAL_MS, false, level)
            ThermalLevel.MODERATE ->
                ThermalDecision(true, MODERATE_MIN_INTERVAL_MS, false, level)
            ThermalLevel.SEVERE, ThermalLevel.CRITICAL,
            ThermalLevel.EMERGENCY, ThermalLevel.SHUTDOWN,
            -> ThermalDecision(false, Long.MAX_VALUE, true, level)
        }

    /** Earliest time the next pass may start, given the last pass start. */
    fun nextAllowedMs(level: ThermalLevel, lastPassStartMs: Long?): Long {
        val decision = decisionFor(level)
        if (!decision.allowPerception) return Long.MAX_VALUE
        if (lastPassStartMs == null || decision.minIntervalMs == 0L) return Long.MIN_VALUE
        return lastPassStartMs + decision.minIntervalMs
    }

    fun mayRun(level: ThermalLevel, lastPassStartMs: Long?, nowMs: Long): Boolean =
        nowMs >= nextAllowedMs(level, lastPassStartMs)
}

/**
 * Stateful hysteresis gate. Feed it the current level on every keyframe;
 * it answers whether a describe pass may start now. Clock is injected via
 * [nowMs] parameters so the state machine is deterministic in tests.
 */
class ThermalDutyGate(
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
) {
    private var heatPaused: Boolean = false
    private var coolSinceMs: Long? = null
    private var lastPassStartMs: Long? = null

    init {
        require(cooldownMs >= 0)
    }

    val isHeatPaused: Boolean get() = heatPaused

    fun reset() {
        heatPaused = false
        coolSinceMs = null
        lastPassStartMs = null
    }

    /**
     * Records a thermal sample and decides for a keyframe arriving at
     * [nowMs]. Does not mark a pass as started; call [onPassStarted] when
     * the describe actually begins so coalesced keyframes do not consume
     * the interval budget.
     */
    @Synchronized
    fun mayRun(level: ThermalLevel, nowMs: Long): Boolean {
        val decision = MirageThermalPolicy.decisionFor(level)
        if (decision.heatPaused) {
            heatPaused = true
            coolSinceMs = null
            return false
        }
        if (heatPaused) {
            val since = coolSinceMs ?: nowMs.also { coolSinceMs = it }
            if (nowMs - since < cooldownMs) return false
            heatPaused = false
            coolSinceMs = null
        }
        return MirageThermalPolicy.mayRun(level, lastPassStartMs, nowMs)
    }

    @Synchronized
    fun onPassStarted(nowMs: Long) {
        lastPassStartMs = nowMs
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS: Long = 30_000L
    }
}
