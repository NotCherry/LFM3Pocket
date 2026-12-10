package com.notcherry.lfm3pocket.dictation

import org.junit.Assert.assertArrayEquals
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

        // Verify zero-allocation processInPlace matches process bit-for-bit
        val inPlace = speech300.copyOf()
        DictationAudioPreprocessor.StreamingHighPassFilter().processInPlace(inPlace)
        assertArrayEquals(s300Out, inPlace, 0f)

        // Measure steady-state RMS over second half (ignoring filter startup transient)
        val humAttenDb = 20.0 * log10(rms(hum50, n / 2) / rms(humOut, n / 2))
        val s300DiffDb = abs(20.0 * log10(rms(s300Out, n / 2) / rms(speech300, n / 2)))
        val s1200DiffDb = abs(20.0 * log10(rms(s1200Out, n / 2) / rms(speech1200, n / 2)))

        // 2nd-order Butterworth @ 80 Hz -> ~8.8 dB @ 50 Hz (12 dB/oct below fc)
        assertTrue("50 Hz hum must be attenuated > 8 dB (got $humAttenDb dB)", humAttenDb > 8.0)
        assertTrue("300 Hz speech must stay within 0.5 dB (got $s300DiffDb dB)", s300DiffDb < 0.5)
        assertTrue("1200 Hz speech must stay within 0.2 dB (got $s1200DiffDb dB)", s1200DiffDb < 0.2)
    }

    @Test
    fun levelWindowLiftsQuietSpeakerGatesSilenceAndLeavesLoudRecordingsBitExact() {
        val sr = 16_000
        // Quiet speaker @ -42 dBFS (amplitude ~0.011, RMS ~0.008)
        val quiet = FloatArray(sr) { i -> (0.011 * sin(2.0 * PI * 400.0 * i / sr)).toFloat() }
        val lifted = DictationAudioPreprocessor.levelWindowForInference(quiet)
        val inRms = rms(quiet, 0)
        val outRms = rms(lifted, 0)
        assertTrue("Quiet speaker must be lifted >= 6x (got ${outRms / inRms}x)", outRms / inRms >= 6.0)
        assertTrue("All samples must remain strictly in [-1, 1]", lifted.all { it.isFinite() && abs(it) <= 1.0f })

        // Dead silence @ -65 dBFS (below -55 dBFS noise gate) -> bit-exact untouched
        val silence = FloatArray(sr) { i -> (0.0008 * sin(2.0 * PI * 400.0 * i / sr)).toFloat() }
        val silenceOut = DictationAudioPreprocessor.levelWindowForInference(silence)
        assertArrayEquals(silence, silenceOut, 0f)

        // Already-loud recording with peaks > 0.85 (gain == 1.0) -> bit-exact untouched (no softLimit distortion!)
        val loudNatural = FloatArray(sr) { i -> (0.95 * sin(2.0 * PI * 400.0 * i / sr)).toFloat() }
        val loudNaturalOut = DictationAudioPreprocessor.levelWindowForInference(loudNatural)
        assertArrayEquals(loudNatural, loudNaturalOut, 0f)

        // Quiet signal with sudden high peak -> boosted (gain > 1) and soft-limited strictly <= 1.0
        val quietWithSpike = FloatArray(sr) { i -> if (i % 100 == 0) 0.5f else 0.012f }
        val spikedOut = DictationAudioPreprocessor.levelWindowForInference(quietWithSpike)
        assertTrue("Soft limiter must prevent clipping when gain > 1", spikedOut.all { it.isFinite() && abs(it) <= 1.0f })
    }

    @Test
    fun adaptiveVadDetectsQuietSpeakerAndRejectsHarmonic50HzHum() {
        val sr = 16_000
        // 3.0 s WAV with realistic 50 + 100 + 150 Hz harmonic mains hum + quiet 440 Hz speech in 1..2 s
        val totalSamples = sr * 3
        val pcm = ShortArray(totalSamples) { i ->
            val hum = 0.020 * sin(2.0 * PI * 50.0 * i / sr) +
                0.008 * sin(2.0 * PI * 100.0 * i / sr) +
                0.005 * sin(2.0 * PI * 150.0 * i / sr)
            val speech = if (i in sr until (sr * 2)) 0.030 * sin(2.0 * PI * 440.0 * i / sr) else 0.0
            ((hum + speech) * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        val wavFile = writeTestWav("quiet_speaker_with_harmonic_hum.wav", pcm)

        val windows = DictationAudioPreprocessor.detectSpeechWindowsAdaptive(wavFile)
        assertEquals("Should detect exactly the 1 quiet speech region", 1, windows.size)
        val (startMs, endMs) = windows[0]
        assertTrue("Speech onset should be near 1000 ms (got $startMs)", startMs in 900L..1_150L)
        assertTrue("Speech end should be near 2000 ms (got $endMs)", endMs in 1_900L..2_150L)
    }

    @Test
    fun adaptiveVadAdaptsToMidRecordingNoiseJump() {
        val sr = 16_000
        // 40 s recording:
        // 0..20 s: very quiet room (-60 dBFS)
        // 20..40 s: steady loud HVAC noise (-30 dBFS @ 180 Hz) + one 2 s speech burst at 30..32 s
        val totalSamples = sr * 40
        val pcm = ShortArray(totalSamples) { i ->
            val sec = i.toDouble() / sr
            val noise = if (sec < 20.0) {
                0.001 * sin(2.0 * PI * 180.0 * i / sr)
            } else {
                0.030 * sin(2.0 * PI * 180.0 * i / sr)
            }
            val speech = if (sec in 30.0..32.0) 0.12 * sin(2.0 * PI * 520.0 * i / sr) else 0.0
            ((noise + speech) * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        val wavFile = writeTestWav("mid_recording_noise_jump.wav", pcm)

        val windows = DictationAudioPreprocessor.detectSpeechWindowsAdaptive(wavFile)
        // Must NOT mark the entire 20..40 s noisy half as speech; total detected speech should stay near 2 s
        val totalDetectedMs = windows.sumOf { (s, e) -> e - s }
        assertTrue(
            "Local noise floor must adapt to HVAC jump (expected speech ~2 s, got ${totalDetectedMs}ms in $windows)",
            totalDetectedMs in 1_500L..6_000L,
        )
        assertTrue(
            "Speech burst at 30..32 s must be captured (got $windows)",
            windows.any { (s, e) -> s <= 30_500L && e >= 31_500L },
        )
    }

    @Test
    fun adaptiveVadBridgesShortPausesAndReturnsEmptyOnDigitalSilence() {
        val sr = 16_000
        // Speech 0.5..1.2 s, short 350 ms pause (1.2..1.55 s < 650 ms hangover), speech 1.55..2.3 s
        val pcm = ShortArray(sr * 3) { i ->
            val sec = i.toDouble() / sr
            val active = (sec in 0.5..1.2) || (sec in 1.55..2.3)
            val s = if (active) 0.08 * sin(2.0 * PI * 440.0 * i / sr) else 0.0
            (s * 32767.0).roundToInt().toShort()
        }
        val wavFile = writeTestWav("short_pause_speech.wav", pcm)
        val windows = DictationAudioPreprocessor.detectSpeechWindowsAdaptive(wavFile)
        assertEquals("Short 350 ms pause must be bridged into 1 continuous window", 1, windows.size)
        assertTrue(windows[0].first in 400L..600L)
        assertTrue(windows[0].second in 2_200L..2_400L)

        // Pure digital silence -> 0 windows
        val silenceWav = writeTestWav("digital_silence.wav", ShortArray(sr * 2))
        assertTrue(DictationAudioPreprocessor.detectSpeechWindowsAdaptive(silenceWav).isEmpty())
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
