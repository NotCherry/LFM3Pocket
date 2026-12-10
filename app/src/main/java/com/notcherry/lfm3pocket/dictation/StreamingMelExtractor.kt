package com.notcherry.lfm3pocket.dictation

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

/**
 * Shared stateful 128-bin 10 ms Slaney log-mel spectrogram extractor for Wave 2 live streaming.
 *
 * Applies continuous signal-level pre-emphasis (`y[n] = x[n] - 0.97 * x[n-1]` carried across
 * chunk boundaries, matching NeMo `AudioToMelSpectrogramPreprocessor`) BEFORE 25 ms / 10 ms
 * Hann-windowed framing (`n_fft = 512`, `win = 400`, `hop = 160`, `log_guard = 2^-24`, Slaney
 * 128-bin filterbank 0–8000 Hz).
 *
 * Computes features **once** per incoming audio chunk and exposes:
 * - [MelChunk.frameMajor] (`[frameCount, 128]`) for `NemotronStreamingDiarizer`
 * - [MelChunk.toChannelFirst] (`[128, frameCount]`) for `NemotronStreamingAsrEngine`
 */
class StreamingMelExtractor {
    companion object {
        const val SAMPLE_RATE = 16_000
        const val NUM_MEL_BINS = 128
        const val FRAME_LENGTH = 400 // 25 ms @ 16 kHz
        const val FRAME_SHIFT = 160 // 10 ms @ 16 kHz
        const val N_FFT = 512
        const val PREEMPH = 0.97f
        private const val LOG_GUARD = 5.9604645e-8 // 2^-24 (NeMo AudioToMelSpectrogramPreprocessor)

        private val hannWindow: FloatArray by lazy {
            FloatArray(FRAME_LENGTH) { n ->
                (0.5 - 0.5 * cos(2.0 * PI * n / FRAME_LENGTH)).toFloat()
            }
        }

        private val melFilterbank: Array<FloatArray> by lazy { buildSlaneyMelFilterbank() }

        private fun buildSlaneyMelFilterbank(): Array<FloatArray> {
            val nFreqs = N_FFT / 2 + 1
            val fftFreqs = DoubleArray(nFreqs) { k -> k.toDouble() * SAMPLE_RATE / N_FFT }
            val minMel = hzToSlaneyMel(0.0)
            val maxMel = hzToSlaneyMel(SAMPLE_RATE / 2.0)
            val melPoints = DoubleArray(NUM_MEL_BINS + 2) { i ->
                minMel + (maxMel - minMel) * i / (NUM_MEL_BINS + 1)
            }
            val hzPoints = DoubleArray(NUM_MEL_BINS + 2) { i -> slaneyMelToHz(melPoints[i]) }
            return Array(NUM_MEL_BINS) { m ->
                val left = hzPoints[m]
                val center = hzPoints[m + 1]
                val right = hzPoints[m + 2]
                val enorm = 2.0 / (right - left)
                FloatArray(nFreqs) { k ->
                    val f = fftFreqs[k]
                    val w = when {
                        f <= left || f >= right -> 0.0
                        f < center -> (f - left) / (center - left)
                        else -> (right - f) / (right - center)
                    }
                    (w * enorm).toFloat()
                }
            }
        }

        private fun hzToSlaneyMel(freq: Double): Double {
            val fSp = 200.0 / 3.0
            val minLogHz = 1000.0
            val minLogMel = minLogHz / fSp
            val logStep = ln(6.4) / 27.0
            return if (freq >= minLogHz) minLogMel + ln(freq / minLogHz) / logStep else freq / fSp
        }

        private fun slaneyMelToHz(mel: Double): Double {
            val fSp = 200.0 / 3.0
            val minLogHz = 1000.0
            val minLogMel = minLogHz / fSp
            val logStep = ln(6.4) / 27.0
            return if (mel >= minLogMel) minLogHz * exp(logStep * (mel - minLogMel)) else mel * fSp
        }

        private fun fftRadix2(real: DoubleArray, imag: DoubleArray) {
            val n = real.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while ((j and bit) != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    val tr = real[i]; real[i] = real[j]; real[j] = tr
                    val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
                }
            }
            var len = 2
            while (len <= n) {
                val ang = -2.0 * PI / len
                val wLenR = cos(ang)
                val wLenI = sin(ang)
                var i = 0
                while (i < n) {
                    var wR = 1.0
                    var wI = 0.0
                    for (k in 0 until len / 2) {
                        val uR = real[i + k]
                        val uI = imag[i + k]
                        val vR = real[i + k + len / 2] * wR - imag[i + k + len / 2] * wI
                        val vI = real[i + k + len / 2] * wI + imag[i + k + len / 2] * wR
                        real[i + k] = uR + vR
                        imag[i + k] = uI + vI
                        real[i + k + len / 2] = uR - vR
                        imag[i + k + len / 2] = uI - vI
                        val nextWR = wR * wLenR - wI * wLenI
                        wI = wR * wLenI + wI * wLenR
                        wR = nextWR
                    }
                    i += len
                }
                len = len shl 1
            }
        }
    }

    data class MelChunk(
        /** Frame-major `[frameCount, 128]` float array (directly consumable by Nemotron-3-Diarization). */
        val frameMajor: FloatArray,
        val frameCount: Int,
    ) {
        /** Transposes into channel-first `[128, frameCount]` for Nemotron 3.5 ASR encoder. */
        fun toChannelFirst(): FloatArray {
            if (frameCount <= 0) return FloatArray(0)
            val out = FloatArray(NUM_MEL_BINS * frameCount)
            for (t in 0 until frameCount) {
                val srcOff = t * NUM_MEL_BINS
                for (m in 0 until NUM_MEL_BINS) {
                    out[m * frameCount + t] = frameMajor[srcOff + m]
                }
            }
            return out
        }
    }

    private var carryoverPreemph = FloatArray(0)
    private var prevRawSample: Float = 0f
    private var hasPrevSample: Boolean = false
    private val real = DoubleArray(N_FFT)
    private val imag = DoubleArray(N_FFT)
    private val power = DoubleArray(N_FFT / 2 + 1)

    fun reset() {
        carryoverPreemph = FloatArray(0)
        prevRawSample = 0f
        hasPrevSample = false
    }

    /**
     * Applies continuous pre-emphasis to [pcmChunk], appends to carryover samples, and extracts
     * all complete 10 ms mel frames. Trailing `< FRAME_LENGTH` pre-emphasized samples are carried
     * seamlessly into the next call so streaming output is bit-compatible with single-pass batch
     * extraction.
     */
    fun acceptSamples(pcmChunk: FloatArray): MelChunk {
        if (pcmChunk.isEmpty()) return MelChunk(FloatArray(0), 0)

        // Apply signal-level pre-emphasis continuously across chunk boundaries (NeMo style)
        val preChunk = FloatArray(pcmChunk.size)
        var prev = if (hasPrevSample) prevRawSample else 0f
        for (i in pcmChunk.indices) {
            val curr = pcmChunk[i]
            preChunk[i] = if (i == 0 && !hasPrevSample) curr else (curr - PREEMPH * prev)
            prev = curr
        }
        prevRawSample = prev
        hasPrevSample = true

        val combined = if (carryoverPreemph.isEmpty()) {
            preChunk
        } else {
            FloatArray(carryoverPreemph.size + preChunk.size).also { dst ->
                System.arraycopy(carryoverPreemph, 0, dst, 0, carryoverPreemph.size)
                System.arraycopy(preChunk, 0, dst, carryoverPreemph.size, preChunk.size)
            }
        }
        if (combined.size < FRAME_LENGTH) {
            carryoverPreemph = combined.copyOf()
            return MelChunk(FloatArray(0), 0)
        }

        val frameCount = 1 + (combined.size - FRAME_LENGTH) / FRAME_SHIFT
        val consumedSamples = frameCount * FRAME_SHIFT
        carryoverPreemph = combined.copyOfRange(consumedSamples, combined.size)

        val out = FloatArray(frameCount * NUM_MEL_BINS)
        val window = hannWindow
        val filters = melFilterbank

        for (t in 0 until frameCount) {
            val start = t * FRAME_SHIFT
            real.fill(0.0)
            imag.fill(0.0)
            for (n in 0 until FRAME_LENGTH) {
                real[n] = (combined[start + n] * window[n]).toDouble()
            }
            fftRadix2(real, imag)
            for (k in 0..N_FFT / 2) {
                power[k] = real[k] * real[k] + imag[k] * imag[k]
            }
            val rowOff = t * NUM_MEL_BINS
            for (m in 0 until NUM_MEL_BINS) {
                val w = filters[m]
                var energy = 0.0
                for (k in 0..N_FFT / 2) {
                    val wk = w[k]
                    if (wk != 0f) energy += wk * power[k]
                }
                out[rowOff + m] = ln(energy + LOG_GUARD).toFloat()
            }
        }
        return MelChunk(frameMajor = out, frameCount = frameCount)
    }
}
