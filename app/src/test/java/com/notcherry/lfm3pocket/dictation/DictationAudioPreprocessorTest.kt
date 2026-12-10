package com.notcherry.lfm3pocket.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class DictationAudioPreprocessorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun highPass80HzAttenuates50HzHumAndPreservesSpeechFrequencies() {
        val sr = 16_000
        val n = sr // 1.0 s
        val hum50 = FloatArray(n) { i -> (0.5 * sin(2.0 * PI * 50.0 * i / sr)).toFloat() }
        val speech300 = FloatArray(n) { i -> (0.5 * sin(2.0 * PI * 300.0 * i / sr)).toFloat() }
        val speech1200 = FloatArray(n) { i -> (0.5 * sin(2.0 * PI * 1200.0 * i / sr)).toFloat() }

        val humOut = DictationAudioPreprocessor.highPass80Hz(hum50)
        val s300Out = DictationAudioPreprocessor.highPass80Hz(speech300)
        val s1200Out = DictationAudioPreprocessor.highPass80Hz(speech1200)

        // Measure steady-state RMS over second half (ignoring filter startup transient)
        val humAttenDb = 20.0 * log10(rms(hum50, n / 2) / rms(humOut, n / 2))
        val s300DiffDb = abs(20.0 * log10(rms(s300Out, n / 2) / rms(speech300, n / 2)))
        val s1200DiffDb = abs(20.0 * log10(rms(s1200Out, n / 2) / rms(speech1200, n / 2)))

        // 2nd-order Butterworth @ 80 Hz -> ~8.9 dB @ 50 Hz (12 dB/oct below fc)
        assertTrue("50 Hz hum must be attenuated > 8 dB (got $humAttenDb dB)", humAttenDb > 8.0)
        assertTrue("300 Hz speech must stay within 0.5 dB (got $s300DiffDb dB)", s300DiffDb < 0.5)
        assertTrue("1200 Hz speech must stay within 0.2 dB (got $s1200DiffDb dB)", s1200DiffDb < 0.2)
    }

    @Test
    fun levelWindowLiftsQuietSpeakerGatesSilenceAndSoftLimitsPeaks() {
        val sr = 16_000
        // Quiet speaker @ -42 dBFS (amplitude ~0.011, RMS ~0.008)
        val quiet = FloatArray(sr) { i -> (0.011 * sin(2.0 * PI * 400.0 * i / sr)).toFloat() }
        val lifted = DictationAudioPreprocessor.levelWindowForInference(quiet)
        val inRms = rms(quiet, 0)
        val outRms = rms(lifted, 0)
        assertTrue("Quiet speaker must be lifted >= 6x (got ${outRms / inRms}x)", outRms / inRms >= 6.0)
        assertTrue("All samples must remain strictly in [-1, 1]", lifted.all { it.isFinite() && abs(it) <= 1.0f })

        // Dead silence @ -65 dBFS (amplitude 0.0008 -> below -55 dBFS noise gate)
        val silence = FloatArray(sr) { i -> (0.0008 * sin(2.0 * PI * 400.0 * i / sr)).toFloat() }
        val silenceOut = DictationAudioPreprocessor.levelWindowForInference(silence)
        assertEquals(rms(silence, 0), rms(silenceOut, 0), 1e-5)

        // Loud signal with sudden spike -> soft-clip limiter keeps all samples strictly <= 1.0
        val loud = FloatArray(sr) { i -> if (i % 100 == 0) 0.99f else 0.02f }
        val loudOut = DictationAudioPreprocessor.levelWindowForInference(loud)
        assertTrue("Soft limiter must prevent clipping", loudOut.all { it.isFinite() && abs(it) <= 1.0f })
    }

    @Test
    fun streamingLevelerTracksLoudAndQuietChunksSmoothly() {
        val leveler = DictationAudioPreprocessor.StreamingRmsLeveler()
        val sr = 16_000
        val quietChunk = FloatArray(sr / 2) { i -> (0.012 * sin(2.0 * PI * 440.0 * i / sr)).toFloat() }
        val loudChunk = FloatArray(sr / 2) { i -> (0.5 * sin(2.0 * PI * 440.0 * i / sr)).toFloat() }

        val out1 = leveler.process(quietChunk)
        val out2 = leveler.process(quietChunk)
        val out3 = leveler.process(loudChunk)
        assertTrue(rms(out2, 0) > rms(out1, 0)) // Smooth gradual lift
        assertTrue(out3.all { it.isFinite() && abs(it) <= 1.0f })
    }

    @Test
    fun adaptiveVadDetectsQuietSpeakerAndRejectsSteady50HzHum() {
        val sr = 16_000
        // 3.0 s WAV:
        // 0.0..1.0 s: steady -35 dBFS 50 Hz mains hum (amplitude 0.025, peak ~820 -> old peak>=700 triggered!)
        // 1.0..2.0 s: quiet -38 dBFS 440 Hz speech (amplitude 0.018, peak ~590 -> old peak>=700 missed!)
        // 2.0..3.0 s: steady 50 Hz hum
        val totalSamples = sr * 3
        val pcm = ShortArray(totalSamples) { i ->
            val hum = 0.025 * sin(2.0 * PI * 50.0 * i / sr)
            val speech = if (i in sr until (sr * 2)) 0.018 * sin(2.0 * PI * 440.0 * i / sr) else 0.0
            ((hum + speech) * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        val wavFile = writeTestWav("quiet_speaker_with_hum.wav", pcm)

        val windows = DictationAudioPreprocessor.detectSpeechWindowsAdaptive(wavFile)
        assertEquals("Should detect exactly the 1 quiet speech region", 1, windows.size)
        val (startMs, endMs) = windows[0]
        assertTrue("Speech onset should be near 1000 ms (got $startMs)", startMs in 900L..1_150L)
        assertTrue("Speech end should be near 2000 ms (got $endMs)", endMs in 1_900L..2_150L)

        val snrDb = DictationAudioPreprocessor.estimateSnrDb(wavFile)
        assertTrue("SNR should be positive when speech is above filtered hum (got $snrDb dB)", snrDb > 3f)
    }

    private fun rms(samples: FloatArray, startIdx: Int): Double {
        var sumSq = 0.0
        var count = 0
        for (i in startIdx until samples.size) {
            val v = samples[i].toDouble()
            sumSq += v * v
            count++
        }
        return sqrt(sumSq / count.coerceAtLeast(1))
    }

    private fun writeTestWav(name: String, pcm: ShortArray): File {
        val file = tmp.newFile(name)
        val pcmBytes = ByteArray(pcm.size * 2)
        for (i in pcm.indices) {
            val s = pcm[i].toInt()
            pcmBytes[i * 2] = (s and 0xFF).toByte()
            pcmBytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        FileOutputStream(file).use { out ->
            out.write(DictationAudioRecorder.buildWavHeader(pcmBytes.size.toLong()))
            out.write(pcmBytes)
        }
        return file
    }
}
