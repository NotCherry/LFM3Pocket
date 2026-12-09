package com.notcherry.lfm3pocket.dictation

import android.media.AudioFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class DictationAudioImporterTest {

    private fun shortsToLeBytes(vararg samples: Short): ByteArray {
        val bb = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) bb.putShort(s)
        return bb.array()
    }

    @Test
    fun downmixesStereoToMonoAtTargetSampleRate() {
        val stereo = shortsToLeBytes(
            1000, 3000, // avg = 2000
            -4000, 0, // avg = -2000
            32000, 32000, // avg = 32000
        )
        val out = DictationAudioImporter.downmixAndResampleTo16kMono(
            pcm16Le = stereo,
            srcSampleRate = 16_000,
            srcChannels = 2,
        )
        assertEquals(3, out.size)
        assertEquals(2000.toShort(), out[0])
        assertEquals((-2000).toShort(), out[1])
        assertEquals(32000.toShort(), out[2])
    }

    @Test
    fun streaming44100To16000Across1152FrameChunksHasZeroDriftAndNoBoundaryClicks() {
        val srcRate = 44_100
        val dstRate = 16_000
        val chunkFrames = 1_152 // standard MP3 frame size
        val numChunks = 100
        val totalIn = chunkFrames * numChunks // 115,200 frames (~2.612 s)

        val resampler = DictationAudioImporter.StreamingPcmResampler(srcRate, dstRate)
        val allOut = ArrayList<Short>()
        var sampleIdx = 0
        for (c in 0 until numChunks) {
            val chunk = FloatArray(chunkFrames) {
                val t = sampleIdx++.toDouble() / srcRate.toDouble()
                (sin(2.0 * PI * 440.0 * t) * 16_000.0).toFloat()
            }
            val resampled = resampler.process(chunk)
            for (s in resampled) allOut.add(s)
        }

        val expectedSamples = (totalIn.toDouble() * dstRate.toDouble() / srcRate.toDouble()).toInt()
        assertTrue(
            "Expected $expectedSamples ± 1 samples, got ${allOut.size}",
            abs(allOut.size - expectedSamples) <= 1,
        )

        // Check continuity after filter warm-up: max delta for a 440 Hz sine @ 16 kHz amp 16000
        // is 2*pi*440/16000 * 16000 ≈ 2765. Any boundary click would spike far higher.
        var maxStep = 0
        for (i in 32 until allOut.size) {
            val step = abs(allOut[i].toInt() - allOut[i - 1].toInt())
            if (step > maxStep) maxStep = step
        }
        assertTrue("Boundary click detected: maxStep=$maxStep", maxStep < 3_500)
    }

    @Test
    fun lowPassFilterAttenuatesAliasingFrequencyAboveNyquist() {
        val srcRate = 48_000
        val dstRate = 16_000
        val totalFrames = 4_800 // 100 ms

        fun rmsAfterResample(freqHz: Double): Double {
            val resampler = DictationAudioImporter.StreamingPcmResampler(srcRate, dstRate)
            val input = FloatArray(totalFrames) { i ->
                (sin(2.0 * PI * freqHz * i / srcRate) * 20_000.0).toFloat()
            }
            val out = resampler.process(input)
            var sumSq = 0.0
            // Skip initial 32 samples of filter transient
            val start = 32
            for (i in start until out.size) sumSq += out[i].toDouble() * out[i].toDouble()
            return sqrt(sumSq / (out.size - start))
        }

        val speechRms = rmsAfterResample(1_000.0)
        val aliasingRms = rmsAfterResample(18_000.0) // > 8 kHz Nyquist of 16 kHz
        assertTrue("Speech band should pass cleanly (rms=$speechRms)", speechRms > 10_000.0)
        assertTrue(
            "18 kHz tone must be strongly attenuated (aliasingRms=$aliasingRms vs speechRms=$speechRms)",
            aliasingRms < speechRms * 0.15,
        )
    }

    @Test
    fun upsamples8kHzMonoTo16kHzWithLinearInterpolation() {
        val resampler = DictationAudioImporter.StreamingPcmResampler(8_000, 16_000)
        val out = resampler.process(floatArrayOf(0f, 1000f, 2000f, 3000f))
        assertEquals(7, out.size)
        assertEquals(0.toShort(), out[0])
        assertEquals(500.toShort(), out[1])
        assertEquals(1000.toShort(), out[2])
        assertEquals(1500.toShort(), out[3])
    }

    @Test
    fun decodesPcmFloatAndPcm8BitAndRejectsUnsupportedEncoding() {
        val floatBuf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0.5f)
            .putFloat(-1.0f)
            .array()
        val monoFloat = DictationAudioImporter.decodePcmToMonoFloat(
            floatBuf,
            srcChannels = 2,
            pcmEncoding = AudioFormat.ENCODING_PCM_FLOAT,
        )
        assertEquals(1, monoFloat.size)
        assertEquals(-0.25f * 32767f, monoFloat[0], 2.0f)

        val pcm8 = byteArrayOf(128.toByte(), 255.toByte()) // 0 and +32512 -> avg +16256
        val mono8 = DictationAudioImporter.decodePcmToMonoFloat(
            pcm8,
            srcChannels = 2,
            pcmEncoding = AudioFormat.ENCODING_PCM_8BIT,
        )
        assertEquals(1, mono8.size)
        assertEquals(16_256f, mono8[0], 256f)

        var threw = false
        try {
            DictationAudioImporter.decodePcmToMonoFloat(byteArrayOf(1, 2, 3, 4), 1, 9999)
        } catch (_: IOException) {
            threw = true
        }
        assertTrue("Unsupported PCM encoding must throw IOException", threw)
    }

    @Test
    fun returnsEmptyOnInvalidOrEmptyInput() {
        assertTrue(DictationAudioImporter.downmixAndResampleTo16kMono(ByteArray(0), 16_000, 1).isEmpty())
        assertTrue(DictationAudioImporter.downmixAndResampleTo16kMono(ByteArray(1), 16_000, 1).isEmpty())
        assertTrue(DictationAudioImporter.downmixAndResampleTo16kMono(ByteArray(4), 0, 1).isEmpty())
        assertTrue(DictationAudioImporter.downmixAndResampleTo16kMono(ByteArray(4), 16_000, 0).isEmpty())
    }

    @Test
    fun stripAudioExtensionPreservesPolishNamesAndHandlesFallback() {
        assertEquals("Spotkanie zespołu", DictationAudioImporter.stripAudioExtension("Spotkanie zespołu.m4a", "Fallback"))
        assertEquals("recording.v2", DictationAudioImporter.stripAudioExtension("recording.v2.wav", "Fallback"))
        assertEquals("Fallback", DictationAudioImporter.stripAudioExtension("   ", "Fallback"))
    }
}
