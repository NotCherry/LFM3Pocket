package com.notcherry.lfm3pocket

import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraAndMiragePerfTest {
    private fun repoRoot(): Path {
        var dir = Path.of("").toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) dir = dir.parent
        assertNotNull(dir)
        return dir!!
    }

    private fun grayRgb(yVal: Int): Triple<Byte, Byte, Byte> {
        val yy = 298 * (yVal - 16).coerceAtLeast(0)
        val c = ((yy + 128) shr 8).coerceIn(0, 255).toByte()
        return Triple(c, c, c)
    }

    private fun pixelAt(frame: RgbFrame, x: Int, y: Int): Triple<Byte, Byte, Byte> {
        val i = (y * frame.width + x) * 3
        return Triple(frame.packedRgb[i], frame.packedRgb[i + 1], frame.packedRgb[i + 2])
    }

    @Test
    fun convertMatchesAllFourRotationsOnAsymmetricFrame() {
        // 4x2 frame with distinct luma values per pixel and neutral U/V (128).
        val width = 4
        val height = 2
        val yBytes = byteArrayOf(
            20, 60, 100, 140.toByte(),
            180.toByte(), 200.toByte(), 220.toByte(), 240.toByte(),
        )
        val neutral = ByteArray(4) { 128.toByte() }
        val yPlane = YuvPlane(yBytes, width, 1)
        val uPlane = YuvPlane(neutral, 2, 1)
        val vPlane = YuvPlane(neutral, 2, 1)

        val r0 = YuvToRgb.convert(yPlane, uPlane, vPlane, width, height, 0)
        assertEquals(4, r0.width)
        assertEquals(2, r0.height)
        assertEquals(grayRgb(20), pixelAt(r0, 0, 0))
        assertEquals(grayRgb(140), pixelAt(r0, 3, 0))
        assertEquals(grayRgb(180), pixelAt(r0, 0, 1))
        assertEquals(grayRgb(240), pixelAt(r0, 3, 1))

        val r90 = YuvToRgb.convert(yPlane, uPlane, vPlane, width, height, 90)
        assertEquals(2, r90.width)
        assertEquals(4, r90.height)
        assertEquals(grayRgb(20), pixelAt(r90, 1, 0))
        assertEquals(grayRgb(140), pixelAt(r90, 1, 3))
        assertEquals(grayRgb(180), pixelAt(r90, 0, 0))
        assertEquals(grayRgb(240), pixelAt(r90, 0, 3))

        val r180 = YuvToRgb.convert(yPlane, uPlane, vPlane, width, height, 180)
        assertEquals(4, r180.width)
        assertEquals(2, r180.height)
        assertEquals(grayRgb(20), pixelAt(r180, 3, 1))
        assertEquals(grayRgb(140), pixelAt(r180, 0, 1))
        assertEquals(grayRgb(180), pixelAt(r180, 3, 0))
        assertEquals(grayRgb(240), pixelAt(r180, 0, 0))

        val r270 = YuvToRgb.convert(yPlane, uPlane, vPlane, width, height, 270)
        assertEquals(2, r270.width)
        assertEquals(4, r270.height)
        assertEquals(grayRgb(20), pixelAt(r270, 0, 3))
        assertEquals(grayRgb(140), pixelAt(r270, 0, 0))
        assertEquals(grayRgb(180), pixelAt(r270, 1, 3))
        assertEquals(grayRgb(240), pixelAt(r270, 1, 0))
    }

    @Test
    fun extractLumaMatchesLumaFrameAcrossStridesAndReusesDest() {
        val width = 4
        val height = 2

        // Contiguous fast path (rowStride == width, pixelStride == 1).
        val contiguousBytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val contiguousDest = ByteArray(width * height)
        val contiguousOut = YuvToRgb.extractLuma(
            ByteBuffer.wrap(contiguousBytes), width, 1, width, height, contiguousDest,
        )
        assertSame(contiguousDest, contiguousOut.luma)
        assertArrayEquals(
            YuvToRgb.lumaFrame(YuvPlane(contiguousBytes, width, 1), width, height).luma,
            contiguousOut.luma,
        )

        // Row-stride padding path (rowStride > width, pixelStride == 1).
        val paddedBytes = byteArrayOf(10, 20, 30, 40, 99, 99, 50, 60, 70, 80)
        val paddedDest = ByteArray(width * height)
        val paddedOut = YuvToRgb.extractLuma(
            ByteBuffer.wrap(paddedBytes), 6, 1, width, height, paddedDest,
        )
        assertSame(paddedDest, paddedOut.luma)
        assertArrayEquals(
            YuvToRgb.lumaFrame(YuvPlane(paddedBytes, 6, 1), width, height).luma,
            paddedOut.luma,
        )

        // Pixel-stride path (pixelStride == 2).
        val stridedBytes = byteArrayOf(
            11, 0, 22, 0, 33, 0, 44, 0, 0,
            55, 0, 66, 0, 77, 0, 88,
        )
        val stridedDest = ByteArray(width * height)
        val stridedOut = YuvToRgb.extractLuma(
            ByteBuffer.wrap(stridedBytes), 9, 2, width, height, stridedDest,
        )
        assertSame(stridedDest, stridedOut.luma)
        assertArrayEquals(
            YuvToRgb.lumaFrame(YuvPlane(stridedBytes, 9, 2), width, height).luma,
            stridedOut.luma,
        )
    }

    @Test
    fun cameraAndMirageContractsPreventAllocationsAndLifecycleRaces() {
        val root = repoRoot()
        val yuvSrc =
            root.resolve("app/src/main/java/com/notcherry/lfm3pocket/YuvToRgb.kt").toFile().readText()
        val convertBlock = yuvSrc.substring(yuvSrc.indexOf("fun convert("))
        assertFalse("convert() must not allocate Pair via `to`", convertBlock.contains(" to "))

        val mirageSrc =
            root.resolve("app/src/main/java/com/notcherry/lfm3pocket/MirageCameraSession.kt").toFile().readText()
        assertTrue(mirageSrc.contains("if (closed || gen != startGeneration.get()) return@addListener"))
        assertTrue(mirageSrc.contains("synchronized(gateLock) { gate.reset() }"))
        assertTrue(mirageSrc.contains("synchronized(gateLock) { gate.evaluate(lumaFrame, clockMs()) }"))
        assertTrue(mirageSrc.contains("YuvToRgb.extractLuma("))

        val camSrc =
            root.resolve("app/src/main/java/com/notcherry/lfm3pocket/CameraCaptureActivity.kt").toFile().readText()
        assertFalse("CameraCaptureActivity must not unbindAll() in onStop()", camSrc.contains("override fun onStop()"))
        assertTrue(camSrc.contains("override fun onStart()"))
        assertTrue(camSrc.contains("if (imageCapture == null && hasCamera)"))
    }
}
