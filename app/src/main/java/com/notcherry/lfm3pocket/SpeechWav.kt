package com.notcherry.lfm3pocket

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

/** Little-endian PCM16 WAV helpers for generated speech buffers. */
object SpeechWav {
    @JvmStatic
    fun toWav(pcm16le: ByteArray?, sampleRateHz: Int, channels: Int, bitsPerSample: Int): ByteArray {
        require(pcm16le != null && pcm16le.isNotEmpty()) { "pcm" }
        require(
            sampleRateHz >= MIN_SAMPLE_RATE_HZ &&
                channels >= 1 &&
                bitsPerSample == PCM16_BITS &&
                pcm16le.size % 2 == 0,
        ) { "format" }
        try {
            val out = ByteArrayOutputStream(WAV_HEADER_BYTES + pcm16le.size)
            val byteRate = sampleRateHz * channels * bitsPerSample / BITS_PER_BYTE
            val blockAlign = channels * bitsPerSample / BITS_PER_BYTE
            out.write("RIFF".toByteArray(StandardCharsets.US_ASCII))
            writeLe(out, (RIFF_BASE_SIZE + pcm16le.size).toLong(), 4)
            out.write("WAVEfmt ".toByteArray(StandardCharsets.US_ASCII))
            writeLe(out, 16L, 4)
            writeLe(out, 1L, 2)
            writeLe(out, channels.toLong(), 2)
            writeLe(out, sampleRateHz.toLong(), 4)
            writeLe(out, byteRate.toLong(), 4)
            writeLe(out, blockAlign.toLong(), 2)
            writeLe(out, bitsPerSample.toLong(), 2)
            out.write("data".toByteArray(StandardCharsets.US_ASCII))
            writeLe(out, pcm16le.size.toLong(), 4)
            out.write(pcm16le)
            return out.toByteArray()
        } catch (e: IOException) {
            throw IllegalStateException(e)
        }
    }

    private fun writeLe(out: ByteArrayOutputStream, value: Long, bytes: Int) {
        for (i in 0 until bytes) {
            out.write(((value shr (BITS_PER_BYTE * i)) and 0xFFL).toInt())
        }
    }

    private const val MIN_SAMPLE_RATE_HZ = 8_000
    private const val PCM16_BITS = 16
    private const val BITS_PER_BYTE = 8
    private const val WAV_HEADER_BYTES = 44
    private const val RIFF_BASE_SIZE = 36
}
