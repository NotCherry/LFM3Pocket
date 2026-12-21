package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MirageThermalPolicyTest {
    @Test
    fun labelsAndStatusCodesMapToLevels() {
        assertEquals(ThermalLevel.NONE, ThermalLevel.fromLabel("none"))
        assertEquals(ThermalLevel.SEVERE, ThermalLevel.fromLabel(" Severe "))
        assertEquals(ThermalLevel.UNKNOWN, ThermalLevel.fromLabel("code_9"))
        assertEquals(ThermalLevel.UNKNOWN, ThermalLevel.fromLabel(null))
        assertEquals(ThermalLevel.NONE, ThermalLevel.fromStatusCode(0))
        assertEquals(ThermalLevel.MODERATE, ThermalLevel.fromStatusCode(2))
        assertEquals(ThermalLevel.SHUTDOWN, ThermalLevel.fromStatusCode(6))
        assertEquals(ThermalLevel.UNKNOWN, ThermalLevel.fromStatusCode(99))
    }

    @Test
    fun ladderThrottlesThenPauses() {
        assertTrue(MirageThermalPolicy.decisionFor(ThermalLevel.NONE).allowPerception)
        assertEquals(0L, MirageThermalPolicy.decisionFor(ThermalLevel.NONE).minIntervalMs)
        assertEquals(
            MirageThermalPolicy.LIGHT_MIN_INTERVAL_MS,
            MirageThermalPolicy.decisionFor(ThermalLevel.UNKNOWN).minIntervalMs,
        )
        assertTrue(
            MirageThermalPolicy.decisionFor(ThermalLevel.MODERATE).minIntervalMs >
                MirageThermalPolicy.decisionFor(ThermalLevel.LIGHT).minIntervalMs,
        )
        for (level in listOf(
            ThermalLevel.SEVERE,
            ThermalLevel.CRITICAL,
            ThermalLevel.EMERGENCY,
            ThermalLevel.SHUTDOWN,
        )) {
            val decision = MirageThermalPolicy.decisionFor(level)
            assertFalse(decision.allowPerception)
            assertTrue(decision.heatPaused)
        }
    }

    @Test
    fun intervalGateUsesLastPassStart() {
        assertTrue(MirageThermalPolicy.mayRun(ThermalLevel.MODERATE, null, 0L))
        assertFalse(MirageThermalPolicy.mayRun(ThermalLevel.MODERATE, 10_000L, 12_000L))
        assertTrue(
            MirageThermalPolicy.mayRun(
                ThermalLevel.MODERATE,
                10_000L,
                10_000L + MirageThermalPolicy.MODERATE_MIN_INTERVAL_MS,
            ),
        )
        assertFalse(MirageThermalPolicy.mayRun(ThermalLevel.SEVERE, null, Long.MAX_VALUE - 1))
    }

    @Test
    fun gatePausesOnHeatAndNeedsCooldownToResume() {
        val gate = ThermalDutyGate(cooldownMs = 30_000L)
        assertTrue(gate.mayRun(ThermalLevel.NONE, 0L))
        gate.onPassStarted(0L)
        assertFalse(gate.mayRun(ThermalLevel.SEVERE, 1_000L))
        assertTrue(gate.isHeatPaused)
        // Cool reading starts the cooldown; still paused until it elapses.
        assertFalse(gate.mayRun(ThermalLevel.LIGHT, 2_000L))
        assertFalse(gate.mayRun(ThermalLevel.LIGHT, 31_999L))
        assertTrue(gate.mayRun(ThermalLevel.LIGHT, 32_000L))
        assertFalse(gate.isHeatPaused)
    }

    @Test
    fun flappingBackToSevereRestartsCooldown() {
        val gate = ThermalDutyGate(cooldownMs = 10_000L)
        assertFalse(gate.mayRun(ThermalLevel.CRITICAL, 0L))
        assertFalse(gate.mayRun(ThermalLevel.NONE, 1_000L))
        assertFalse(gate.mayRun(ThermalLevel.SEVERE, 5_000L))
        assertFalse(gate.mayRun(ThermalLevel.NONE, 6_000L))
        assertFalse(gate.mayRun(ThermalLevel.NONE, 15_999L))
        assertTrue(gate.mayRun(ThermalLevel.NONE, 16_000L))
    }

    @Test
    fun gateEnforcesIntervalOnlyAfterPassStarts() {
        val gate = ThermalDutyGate()
        assertTrue(gate.mayRun(ThermalLevel.MODERATE, 0L))
        // Checking without starting must not consume the budget.
        assertTrue(gate.mayRun(ThermalLevel.MODERATE, 100L))
        gate.onPassStarted(100L)
        assertFalse(gate.mayRun(ThermalLevel.MODERATE, 200L))
        assertTrue(
            gate.mayRun(
                ThermalLevel.MODERATE,
                100L + MirageThermalPolicy.MODERATE_MIN_INTERVAL_MS,
            ),
        )
    }

    @Test
    fun resetClearsPauseAndInterval() {
        val gate = ThermalDutyGate(cooldownMs = 60_000L)
        assertFalse(gate.mayRun(ThermalLevel.SEVERE, 0L))
        gate.reset()
        assertFalse(gate.isHeatPaused)
        assertTrue(gate.mayRun(ThermalLevel.NONE, 1L))
    }
}
