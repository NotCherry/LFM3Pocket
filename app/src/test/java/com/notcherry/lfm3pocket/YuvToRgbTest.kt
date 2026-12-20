package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class YuvToRgbTest {
    private fun plane(w: Int, h: Int, value: Int, rowPad: Int = 0, pixelStride: Int = 1): YuvPlane {
        val rowStride = w * pixelStride + rowPad
        val bytes = ByteArray(rowStride * h) { 0x55 }
        for (y in 0 until h) {
            for (x in 0 until w) bytes[y * rowStride + x * pixelStride] = value.toByte()
        }
        return YuvPlane(bytes, rowStride, pixelStride)
    }

    @Test
    fun neutralChromaGivesGray() {
        val rgb = YuvToRgb.convert(plane(4, 4, 128), plane(2, 2, 128), plane(2, 2, 128), 4, 4)
        assertEquals(12 * 4, rgb.packedRgb.size)
        for (i in rgb.packedRgb.indices step 3) {
            val r = rgb.packedRgb[i].toInt() and 0xFF
            val g = rgb.packedRgb[i + 1].toInt() and 0xFF
            val b = rgb.packedRgb[i + 2].toInt() and 0xFF
            assertTrue("gray $r/$g/$b", kotlin.math.abs(r - g) <= 2 && kotlin.math.abs(g - b) <= 2)
            assertTrue(r in 120..140)
        }
    }

    @Test
    fun respectsRowAndPixelStride() {
        val y = plane(4, 2, 235, rowPad = 8, pixelStride = 2)
        val luma = YuvToRgb.lumaFrame(y, 4, 2)
        assertTrue(luma.luma.all { (it.toInt() and 0xFF) == 235 })
        val rgb = YuvToRgb.convert(y, plane(2, 1, 128), plane(2, 1, 128), 4, 2)
        assertTrue((rgb.packedRgb[0].toInt() and 0xFF) > 240)
    }

    @Test
    fun rotationSwapsDimensionsAndMovesPixels() {
        // 2x1: left white, right black. Rotated 90 CW -> 1x2: top white.
        val yBytes = byteArrayOf(235.toByte(), 16)
        val y = YuvPlane(yBytes, 2, 1)
        val uv = plane(1, 1, 128)
        val rgb = YuvToRgb.convert(y, uv, uv, 2, 1, rotationDegrees = 90)
        assertEquals(1, rgb.width)
        assertEquals(2, rgb.height)
        assertTrue((rgb.packedRgb[0].toInt() and 0xFF) > 240)
        assertTrue((rgb.packedRgb[3].toInt() and 0xFF) < 16)
        val rgb270 = YuvToRgb.convert(y, uv, uv, 2, 1, rotationDegrees = 270)
        assertTrue((rgb270.packedRgb[0].toInt() and 0xFF) < 16)
    }

    @Test
    fun rejectsBadRotation() {
        assertThrows(IllegalArgumentException::class.java) {
            YuvToRgb.convert(plane(2, 2, 128), plane(1, 1, 128), plane(1, 1, 128), 2, 2, 45)
        }
    }
}
