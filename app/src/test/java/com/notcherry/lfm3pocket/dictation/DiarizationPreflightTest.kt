package com.notcherry.lfm3pocket.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiarizationPreflightTest {

    @Test
    fun `low memory flag triggers SkippedLowMemory even when avail looks large`() {
        val res = NeuralSpeakerDiarizer.evaluateMemoryHeadroom(
            availMb = 900L,
            lowMemory = true,
            requiredMb = 600L,
        )
        assertTrue(res is NeuralSpeakerDiarizer.PreflightResult.LowMemory)
        val low = res as NeuralSpeakerDiarizer.PreflightResult.LowMemory
        assertEquals(900L, low.availMb)
        assertEquals(600L, low.requiredMb)
    }

    @Test
    fun `available ram below threshold triggers LowMemory`() {
        val res = NeuralSpeakerDiarizer.evaluateMemoryHeadroom(
            availMb = 380L,
            lowMemory = false,
            requiredMb = 600L,
        )
        assertEquals(NeuralSpeakerDiarizer.PreflightResult.LowMemory(380L, 600L), res)
    }

    @Test
    fun `sufficient headroom returns Ok`() {
        val res = NeuralSpeakerDiarizer.evaluateMemoryHeadroom(
            availMb = 1_200L,
            lowMemory = false,
            requiredMb = 600L,
        )
        assertEquals(NeuralSpeakerDiarizer.PreflightResult.Ok, res)
    }

    @Test
    fun `exact threshold returns Ok and one mb below returns LowMemory`() {
        assertEquals(
            NeuralSpeakerDiarizer.PreflightResult.Ok,
            NeuralSpeakerDiarizer.evaluateMemoryHeadroom(availMb = 600L, lowMemory = false, requiredMb = 600L),
        )
        assertEquals(
            NeuralSpeakerDiarizer.PreflightResult.LowMemory(599L, 600L),
            NeuralSpeakerDiarizer.evaluateMemoryHeadroom(availMb = 599L, lowMemory = false, requiredMb = 600L),
        )
    }

    @Test
    fun `negative available memory coerces to zero`() {
        assertEquals(
            NeuralSpeakerDiarizer.PreflightResult.LowMemory(0L, 600L),
            NeuralSpeakerDiarizer.evaluateMemoryHeadroom(availMb = -10L, lowMemory = false, requiredMb = 600L),
        )
    }
}
