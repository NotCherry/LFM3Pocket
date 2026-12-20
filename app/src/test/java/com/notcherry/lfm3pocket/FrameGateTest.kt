package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameGateTest {
    private fun frame(w: Int = 160, h: Int = 120, fill: (Int, Int) -> Int): LumaFrame {
        val bytes = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) bytes[y * w + x] = fill(x, y).toByte()
        return LumaFrame(w, h, bytes)
    }

    /** Sharp checkerboard-ish texture, mean ~128. */
    private fun textured(seed: Int = 0): LumaFrame = frame { x, y ->
        if (((x + seed) / 8 + y / 8) % 2 == 0) 200 else 56
    }

    /** Different scene: inverted bands. */
    private fun otherScene(): LumaFrame = frame { x, y ->
        if ((x / 16) % 2 == 0) 210 else 46
    }

    private fun feed(gate: FrameGate, f: LumaFrame, startMs: Long, count: Int): List<FrameGateDecision> =
        (0 until count).map { gate.evaluate(f, startMs + it * 100L) }

    @Test
    fun emitsAfterStableFramesThenSuppressesUnchanged() {
        val gate = FrameGate()
        val decisions = feed(gate, textured(), 0, 6)
        val emits = decisions.filterIsInstance<FrameGateDecision.Emit>()
        assertEquals(1, emits.size)
        assertEquals(200L, emits[0].event.atMs)
        assertTrue(decisions.last() is FrameGateDecision.Reject)
        assertEquals(
            FrameGateReject.UNCHANGED,
            (decisions.last() as FrameGateDecision.Reject).reason,
        )
    }

    @Test
    fun rejectsDarkBrightAndBlurry() {
        val gate = FrameGate()
        val dark = gate.evaluate(frame { _, _ -> 4 }, 0) as FrameGateDecision.Reject
        assertEquals(FrameGateReject.TOO_DARK, dark.reason)
        val bright = gate.evaluate(frame { _, _ -> 250 }, 100) as FrameGateDecision.Reject
        assertEquals(FrameGateReject.TOO_BRIGHT, bright.reason)
        val flat = gate.evaluate(frame { _, _ -> 128 }, 200) as FrameGateDecision.Reject
        assertEquals(FrameGateReject.BLURRY, flat.reason)
    }

    @Test
    fun motionResetsStability() {
        val gate = FrameGate()
        feed(gate, textured(), 0, 2)
        val moved = gate.evaluate(otherScene(), 200) as FrameGateDecision.Reject
        assertEquals(FrameGateReject.MOVING, moved.reason)
        // Needs full stable run again after the move.
        val after = feed(gate, otherScene(), 300, 3)
        assertEquals(1, after.filterIsInstance<FrameGateDecision.Emit>().size)
    }

    @Test
    fun sceneChangeEmitsAndRateLimitCoalesces() {
        val gate = FrameGate(FrameGateConfig(minIntervalMs = 1_500))
        feed(gate, textured(), 0, 3) // emit at 200
        // Change scene inside rate-limit window: stable but rate-limited.
        val limited = feed(gate, otherScene(), 400, 5)
        assertTrue(limited.any {
            it is FrameGateDecision.Reject && it.reason == FrameGateReject.RATE_LIMITED
        })
        assertEquals(0, limited.filterIsInstance<FrameGateDecision.Emit>().size)
        // After window, same (now unchanged) scene emits as coalesced.
        val later = gate.evaluate(otherScene(), 2_000)
        assertTrue(later is FrameGateDecision.Emit)
        assertTrue((later as FrameGateDecision.Emit).event.coalesced)
        assertEquals(2L, gate.eventsEmitted)
    }

    @Test
    fun documentHintForBrightHighEdgeFrame() {
        val gate = FrameGate()
        val doc = frame { x, y -> if ((x / 4 + y / 12) % 3 == 0) 40 else 235 }
        val metrics = gate.measure(doc)
        assertEquals(FrameHint.DOCUMENT, metrics.hint)
        assertTrue(metrics.brightFraction > 0.45)
    }

    @Test
    fun dHashDistinguishesScenes() {
        val a = FrameGate.dHash(textured())
        val b = FrameGate.dHash(otherScene())
        assertTrue(FrameGate.hamming(a, b) >= 10)
        assertEquals(0, FrameGate.hamming(a, a))
    }

    @Test
    fun gateAndConversionStayCheapAt640x480() {
        val big = frame(640, 480) { x, y -> if ((x / 16 + y / 16) % 2 == 0) 200 else 56 }
        val gate = FrameGate()
        repeat(20) { gate.evaluate(big, it * 100L) } // warm up
        val start = System.nanoTime()
        repeat(100) { gate.evaluate(big, 10_000L + it * 100L) }
        val gateMs = (System.nanoTime() - start) / 1_000_000.0 / 100
        val y = YuvPlane(big.luma, 640, 1)
        val uv = YuvPlane(ByteArray(320 * 240) { 128.toByte() }, 320, 1)
        repeat(5) { YuvToRgb.convert(y, uv, uv, 640, 480) }
        val startRgb = System.nanoTime()
        repeat(50) { YuvToRgb.convert(y, uv, uv, 640, 480) }
        val rgbMs = (System.nanoTime() - startRgb) / 1_000_000.0 / 50
        println("FrameGate evaluate 640x480: $gateMs ms/frame; YUV->RGB: $rgbMs ms/frame")
        assertTrue("gate $gateMs ms", gateMs < 16.0)
        assertTrue("rgb $rgbMs ms", rgbMs < 33.0)
    }
}
