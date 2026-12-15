package com.notcherry.lfm3pocket

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import kotlin.math.abs

/** Trims leading and trailing silence from 16 kHz mono PCM16 WAV bytes (header-inclusive). */
object VoiceSilenceTrim {
    private const val RATE = 16_000

    /** Do not trim slices shorter than this after trimming (keeps short Polish words). */
    private const val MIN_PCM_BYTES = RATE / 4 * 2

    /** @return trimmed WAV bytes, or the original file bytes when trim would be too aggressive */
    @JvmStatic
    fun trimWav(wav: ByteArray?, energyThreshold: Int): ByteArray? {
        if (wav == null || !hasRiffWaveHeader(wav)) return wav
        val dataOffset = findDataChunk(wav)
        val dataLen = if (dataOffset >= 0) wav.size - dataOffset else -1
        return if (dataLen < MIN_PCM_BYTES) wav else trimDataSlice(wav, dataOffset, dataLen, energyThreshold)
    }

    private fun hasRiffWaveHeader(wav: ByteArray): Boolean =
        wav.size > 44 && "RIFF" == readAscii(wav, 0, 4) && "WAVE" == readAscii(wav, 8, 4)

    private fun trimDataSlice(wav: ByteArray, dataOffset: Int, dataLen: Int, energyThreshold: Int): ByteArray {
        val first = firstLoudSample(wav, dataOffset, dataLen, energyThreshold)
        val last = lastLoudSample(wav, dataOffset, dataLen, energyThreshold)
        val trimmedLen = if (first >= 0 && last >= first) (last - first + 1) * 2 else -1
        return if (trimmedLen < MIN_PCM_BYTES) {
            wav
        } else {
            val out = ByteArray(44 + trimmedLen)
            System.arraycopy(wav, 0, out, 0, 44)
            System.arraycopy(wav, dataOffset + first * 2, out, 44, trimmedLen)
            patchHeader(out, trimmedLen)
            out
        }
    }

    private fun patchHeader(wav: ByteArray, pcmBytes: Int) {
        val h = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        h.putInt(4, 36 + pcmBytes)
        h.putInt(40, pcmBytes)
    }

    private fun findDataChunk(wav: ByteArray): Int {
        var pos = 12
        while (pos + 8 <= wav.size) {
            val id = readAscii(wav, pos, 4)
            val size = ByteBuffer.wrap(wav, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if ("data" == id) return pos + 8
            pos += 8 + size
        }
        return -1
    }

    private fun firstLoudSample(wav: ByteArray, dataOffset: Int, dataLen: Int, threshold: Int): Int {
        val samples = dataLen / 2
        for (i in 0 until samples) {
            val sample = pcm16At(wav, dataOffset, i)
            if (abs(sample) >= threshold) return i
        }
        return -1
    }

    private fun lastLoudSample(wav: ByteArray, dataOffset: Int, dataLen: Int, threshold: Int): Int {
        val samples = dataLen / 2
        for (i in samples - 1 downTo 0) {
            val sample = pcm16At(wav, dataOffset, i)
            if (abs(sample) >= threshold) return i
        }
        return -1
    }

    /** Exposed for JVM tests verifying little-endian PCM sign extension. */
    @JvmStatic
    fun pcm16Sample(wav: ByteArray, dataOffset: Int, index: Int): Int =
        pcm16At(wav, dataOffset, index)

    private fun pcm16At(wav: ByteArray, dataOffset: Int, index: Int): Int {
        val off = dataOffset + index * 2
        return (wav[off].toInt() and 0xFF) or (wav[off + 1].toInt() shl 8)
    }

    private fun readAscii(wav: ByteArray, offset: Int, len: Int): String =
        String(wav, offset, len, StandardCharsets.US_ASCII)
}
