package com.notcherry.lfm3pocket

import java.nio.ByteBuffer

/** One YUV_420_888 plane with its strides, copied out of an ImageProxy. */
data class YuvPlane(val bytes: ByteArray, val rowStride: Int, val pixelStride: Int) {
    init {
        require(rowStride > 0 && pixelStride > 0)
    }

    fun at(x: Int, y: Int): Int = bytes[y * rowStride + x * pixelStride].toInt() and 0xFF

    override fun equals(other: Any?): Boolean =
        other is YuvPlane && rowStride == other.rowStride &&
            pixelStride == other.pixelStride && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int =
        31 * (31 * rowStride + pixelStride) + bytes.contentHashCode()
}

data class RgbFrame(val width: Int, val height: Int, val packedRgb: ByteArray) {
    init {
        require(packedRgb.size == width * height * 3)
    }

    override fun equals(other: Any?): Boolean =
        other is RgbFrame && width == other.width && height == other.height &&
            packedRgb.contentEquals(other.packedRgb)

    override fun hashCode(): Int =
        31 * (31 * width + height) + packedRgb.contentHashCode()
}

/**
 * YUV_420_888 -> packed RGB (BT.601 limited range, integer math) with stride
 * handling and 0/90/180/270 rotation. Pure logic, unit-tested; the camera
 * session copies planes out of the ImageProxy and closes it immediately.
 * YUV is used instead of RGBA_8888 output because the gate needs luma anyway
 * and Mirage takes packed RGB: one conversion on emitted keyframes only,
 * luma-only work on every frame.
 */
object YuvToRgb {
    fun lumaFrame(yPlane: YuvPlane, width: Int, height: Int): LumaFrame {
        val out = ByteArray(width * height)
        for (row in 0 until height) {
            val src = row * yPlane.rowStride
            if (yPlane.pixelStride == 1) {
                System.arraycopy(yPlane.bytes, src, out, row * width, width)
            } else {
                for (col in 0 until width) {
                    out[row * width + col] = yPlane.bytes[src + col * yPlane.pixelStride]
                }
            }
        }
        return LumaFrame(width, height, out)
    }

    @Suppress("LongParameterList") // Planes + strides + dimensions mirror ImageProxy.
    fun extractLuma(
        buffer: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
        width: Int,
        height: Int,
        dest: ByteArray,
    ): LumaFrame {
        require(rowStride > 0 && pixelStride > 0)
        val size = width * height
        require(dest.size == size)
        val dup = buffer.duplicate()
        val basePos = dup.position()
        if (pixelStride == 1 && rowStride == width) {
            dup.get(dest, 0, size)
        } else if (pixelStride == 1) {
            for (row in 0 until height) {
                dup.position(basePos + row * rowStride)
                dup.get(dest, row * width, width)
            }
        } else {
            for (row in 0 until height) {
                val srcRow = basePos + row * rowStride
                val dstRow = row * width
                for (col in 0 until width) {
                    dest[dstRow + col] = dup.get(srcRow + col * pixelStride)
                }
            }
        }
        return LumaFrame(width, height, dest)
    }

    @Suppress("LongParameterList") // Planes + dimensions + rotation mirror ImageProxy.
    fun convert(
        yPlane: YuvPlane,
        uPlane: YuvPlane,
        vPlane: YuvPlane,
        width: Int,
        height: Int,
        rotationDegrees: Int = 0,
    ): RgbFrame {
        require(rotationDegrees in setOf(0, 90, 180, 270)) {
            "rotation must be 0, 90, 180 or 270"
        }
        val outW = if (rotationDegrees == 90 || rotationDegrees == 270) height else width
        val outH = if (rotationDegrees == 90 || rotationDegrees == 270) width else height
        val out = ByteArray(outW * outH * 3)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val yv = yPlane.at(x, y)
                val uv = uPlane.at(x / 2, y / 2) - 128
                val vv = vPlane.at(x / 2, y / 2) - 128
                val yy = 298 * (yv - 16).coerceAtLeast(0)
                val r = clamp((yy + 409 * vv + 128) shr 8)
                val g = clamp((yy - 100 * uv - 208 * vv + 128) shr 8)
                val b = clamp((yy + 516 * uv + 128) shr 8)
                val ox: Int
                val oy: Int
                when (rotationDegrees) {
                    90 -> {
                        ox = height - 1 - y
                        oy = x
                    }
                    180 -> {
                        ox = width - 1 - x
                        oy = height - 1 - y
                    }
                    270 -> {
                        ox = y
                        oy = width - 1 - x
                    }
                    else -> {
                        ox = x
                        oy = y
                    }
                }
                val i = (oy * outW + ox) * 3
                out[i] = r.toByte()
                out[i + 1] = g.toByte()
                out[i + 2] = b.toByte()
            }
        }
        return RgbFrame(outW, outH, out)
    }

    private fun clamp(v: Int): Int = v.coerceIn(0, 255)
}
