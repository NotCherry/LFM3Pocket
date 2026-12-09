package com.notcherry.lfm3pocket.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalThrottlePolicyTest {

    @Test
    fun mapsThermalStatusesToExecutionModes() {
        val normal = ThermalThrottlePolicy.resolve(ThermalThrottlePolicy.STATUS_LIGHT)
        assertEquals(ThermalExecutionMode.NORMAL, normal)
        assertTrue(normal.runLiveAsr)
        assertTrue(normal.runLiveEmbeddings)

        val throttled = ThermalThrottlePolicy.resolve(ThermalThrottlePolicy.STATUS_MODERATE)
        assertEquals(ThermalExecutionMode.THROTTLED, throttled)
        assertTrue(throttled.runLiveAsr)
        assertFalse(throttled.runLiveEmbeddings)
        assertEquals(2, throttled.maxThreads)

        val recordOnly = ThermalThrottlePolicy.resolve(ThermalThrottlePolicy.STATUS_SEVERE)
        assertEquals(ThermalExecutionMode.RECORD_ONLY, recordOnly)
        assertFalse(recordOnly.runLiveAsr)
        assertFalse(recordOnly.runLiveEmbeddings)

        assertEquals(
            ThermalExecutionMode.RECORD_ONLY,
            ThermalThrottlePolicy.resolve(ThermalThrottlePolicy.STATUS_CRITICAL),
        )
    }
}
