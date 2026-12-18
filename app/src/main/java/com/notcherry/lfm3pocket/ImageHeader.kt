package com.notcherry.lfm3pocket

import java.io.File
import java.io.RandomAccessFile

/**
 * Deterministic image-header parser (JPEG SOF, PNG IHDR, WebP VP8X/VP8L/VP8).
 *
 * BitmapFactory behaviour differs between device, JVM stubs and layoutlib
 * (Paparazzi), which made media validation environment-dependent: the same
 * valid JPEG passed on device, threw on JVM stubs and decoded to null under
 * layoutlib. Header dimensions are enough for the size/pixel safety gate;
 * full decode remains a probe, not the source of truth.
 */
@Suppress("TooManyFunctions")
object ImageHeader {
    data class Dimensions(val width: Int, val height: Int)

    private const val MAX_SCAN_BYTES = 256 * 1024

    @JvmStatic
    fun dimensions(file: File?): Dimensions? {
        if (file == null || !file.isFile || file.length() < MIN_HEADER_BYTES) return null
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val head = ByteArray(minOf(file.length(), MAX_SCAN_BYTES.toLong()).toInt())
                raf.readFully(head)
                parse(head)
            }
        } catch (_: Exception) {
            null
        }
    }

    internal fun parse(bytes: ByteArray): Dimensions? = when {
        isJpeg(bytes) -> parseJpeg(bytes)
        isPng(bytes) -> parsePng(bytes)
        isWebP(bytes) -> parseWebP(bytes)
        else -> null
    }

    private fun isJpeg(b: ByteArray): Boolean =
        b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()

    private fun isPng(b: ByteArray): Boolean =
        b.size >= PNG_SIGNATURE.size && PNG_SIGNATURE.indices.all { b[it] == PNG_SIGNATURE[it] }

    private fun isWebP(b: ByteArray): Boolean =
        b.size >= 16 && b.copyOfRange(0, 4).contentEquals("RIFF".toByteArray()) &&
            b.copyOfRange(8, 12).contentEquals("WEBP".toByteArray())

    @Suppress("ReturnCount")
    private fun parseJpeg(b: ByteArray): Dimensions? {
        var offset = 2
        while (offset + 9 < b.size) {
            if (b[offset] != 0xFF.toByte()) return null
            val marker = b[offset + 1].toInt() and 0xFF
            if (marker == 0xD9 || marker == 0xDA) return null
            val length = u16be(b, offset + 2)
            if (length < 2) return null
            if (marker in SOF_MARKERS) {
                val height = u16be(b, offset + 5)
                val width = u16be(b, offset + 7)
                return dimensionsOrNull(width, height)
            }
            offset += 2 + length
        }
        return null
    }

    private fun parsePng(b: ByteArray): Dimensions? {
        if (b.size < 24 || !b.copyOfRange(12, 16).contentEquals("IHDR".toByteArray())) return null
        return dimensionsOrNull(u32be(b, 16), u32be(b, 20))
    }

    private fun parseWebP(b: ByteArray): Dimensions? {
        val chunk = String(b.copyOfRange(12, 16), Charsets.US_ASCII)
        return when (chunk) {
            "VP8X" -> if (b.size >= 30) {
                dimensionsOrNull(1 + u24le(b, 24), 1 + u24le(b, 27))
            } else {
                null
            }
            "VP8L" -> if (b.size >= 25 && b[20] == 0x2F.toByte()) {
                val bits = u32le(b, 21)
                dimensionsOrNull(1 + (bits and 0x3FFF), 1 + ((bits shr 14) and 0x3FFF))
            } else {
                null
            }
            "VP8 " -> if (b.size >= 30) {
                dimensionsOrNull(u16le(b, 26) and 0x3FFF, u16le(b, 28) and 0x3FFF)
            } else {
                null
            }
            else -> null
        }
    }

    private fun dimensionsOrNull(width: Int, height: Int): Dimensions? =
        if (width > 0 && height > 0) Dimensions(width, height) else null

    private fun u16be(b: ByteArray, offset: Int): Int =
        ((b[offset].toInt() and 0xFF) shl 8) or (b[offset + 1].toInt() and 0xFF)

    private fun u32be(b: ByteArray, offset: Int): Int =
        (u16be(b, offset) shl 16) or u16be(b, offset + 2)

    private fun u16le(b: ByteArray, offset: Int): Int =
        (b[offset].toInt() and 0xFF) or ((b[offset + 1].toInt() and 0xFF) shl 8)

    private fun u24le(b: ByteArray, offset: Int): Int =
        u16le(b, offset) or ((b[offset + 2].toInt() and 0xFF) shl 16)

    private fun u32le(b: ByteArray, offset: Int): Int =
        u16le(b, offset) or (u16le(b, offset + 2) shl 16)

    private const val MIN_HEADER_BYTES = 16
    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )
    private val SOF_MARKERS = setOf(
        0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF,
    )
}
