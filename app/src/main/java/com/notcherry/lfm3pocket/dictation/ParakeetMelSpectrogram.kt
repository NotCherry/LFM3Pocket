package com.notcherry.lfm3pocket.dictation

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin 128-bin log-mel spectrogram extractor for Parakeet TDT 0.6B v3
 * (`window=hann`, `frame_length=400`, `frame_shift=160`, `n_fft=512`, `preemph=0.97`,
 * `num_bins=128`, Slaney mel filterbank 0–8000 Hz, NeMo log guard `2^-24`, and
 * `per_feature` mean/stddev normalization computed strictly over real audio frames
 * so tail silence padding never skews short-utterance statistics).
 */
object ParakeetMelSpectrogram {
    const val SAMPLE_RATE = 16_000
    const val NUM_MEL_BINS = 128
    const val FRAME_LENGTH = 400 // 25 ms @ 16 kHz
    const val FRAME_SHIFT = 160 // 10 ms @ 16 kHz
    const val N_FFT = 512
    const val TAIL_PAD_SAMPLES = SAMPLE_RATE * 2 // 2.0 s zero tail padding per sherpa-onnx test_onnx.py
    private const val PREEMPH = 0.97f
    private const val LOG_GUARD = 5.9604645e-8 // 2^-24 matching NeMo AudioToMelSpectrogramPreprocessor
    private const val NORM_EPS = 1e-5

    private val hannWindow: FloatArray by lazy {
        // Periodic Hann window matching librosa/kaldi_native_fbank
        FloatArray(FRAME_LENGTH) { n ->
            (0.5 - 0.5 * cos(2.0 * PI * n / FRAME_LENGTH)).toFloat()
        }
    }

    private val melFilterbank: Array<FloatArray> by lazy { buildSlaneyMelFilterbank() }

    data class Features(
        /** Flattened `[NUM_MEL_BINS, frameCount]` array (channel-first `[1, 128, T]`). */
        val data: FloatArray,
        val frameCount: Int,
        val realFrameCount: Int,
    )

    /**
     * Computes `[128, T]` per-feature normalized log-mel features from 16 kHz mono floats in `[-1, 1]`.
     * Per-feature mean/stddev is computed exclusively over [realFrameCount] (frames overlapping
     * real input audio) so appending 2 s of digital silence does not shift feature statistics on
     * short VAD windows.
     */
    fun extract(pcm16kMono: FloatArray, appendTailPadding: Boolean = true): Features {
        if (pcm16kMono.isEmpty()) return Features(FloatArray(0), 0, 0)

        val paddedLen = if (appendTailPadding) pcm16kMono.size + TAIL_PAD_SAMPLES else pcm16kMono.size
        if (paddedLen < FRAME_LENGTH) return Features(FloatArray(0), 0, 0)

        val frameCount = 1 + (paddedLen - FRAME_LENGTH) / FRAME_SHIFT
        val realFrameCount = if (pcm16kMono.size >= FRAME_LENGTH) {
            (1 + (pcm16kMono.size - FRAME_LENGTH) / FRAME_SHIFT).coerceIn(1, frameCount)
        } else {
            1
        }
        val rawMel = FloatArray(NUM_MEL_BINS * frameCount)

        val real = DoubleArray(N_FFT)
        val imag = DoubleArray(N_FFT)
        val power = DoubleArray(N_FFT / 2 + 1)
        val window = hannWindow
        val filters = melFilterbank

        for (t in 0 until frameCount) {
            val start = t * FRAME_SHIFT
            real.fill(0.0)
            imag.fill(0.0)

            var prev = if (start < pcm16kMono.size) pcm16kMono[start] else 0f
            for (n in 0 until FRAME_LENGTH) {
                val idx = start + n
                val curr = if (idx < pcm16kMono.size) pcm16kMono[idx] else 0f
                val pre = curr - PREEMPH * prev
                prev = curr
                real[n] = (pre * window[n]).toDouble()
            }

            fftRadix2(real, imag)

            for (k in 0..N_FFT / 2) {
                power[k] = real[k] * real[k] + imag[k] * imag[k]
            }

            for (m in 0 until NUM_MEL_BINS) {
                val w = filters[m]
                var energy = 0.0
                for (k in 0..N_FFT / 2) {
                    val wk = w[k]
                    if (wk != 0f) energy += wk * power[k]
                }
                rawMel[m * frameCount + t] = ln(energy + LOG_GUARD).toFloat()
            }
        }

        // Per-feature mean/stddev normalization computed strictly over real audio frames
        if (realFrameCount > 1) {
            for (m in 0 until NUM_MEL_BINS) {
                val rowOff = m * frameCount
                var sum = 0.0
                for (t in 0 until realFrameCount) sum += rawMel[rowOff + t].toDouble()
                val mean = sum / realFrameCount
                var varSum = 0.0
                for (t in 0 until realFrameCount) {
                    val d = rawMel[rowOff + t].toDouble() - mean
                    varSum += d * d
                }
                val std = sqrt(varSum / (realFrameCount - 1)) + NORM_EPS
                for (t in 0 until realFrameCount) {
                    rawMel[rowOff + t] = ((rawMel[rowOff + t].toDouble() - mean) / std).toFloat()
                }
                // Zero-out tail padding frames after normalization so silence stays neutral
                for (t in realFrameCount until frameCount) {
                    rawMel[rowOff + t] = 0f
                }
            }
        }

        return Features(data = rawMel, frameCount = frameCount, realFrameCount = realFrameCount)
    }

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
            val enorm = 2.0 / (right - left) // Slaney area normalization (librosa norm="slaney")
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
        return if (freq >= minLogHz) {
            minLogMel + ln(freq / minLogHz) / logStep
        } else {
            freq / fSp
        }
    }

    private fun slaneyMelToHz(mel: Double): Double {
        val fSp = 200.0 / 3.0
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logStep = ln(6.4) / 27.0
        return if (mel >= minLogMel) {
            minLogHz * exp(logStep * (mel - minLogMel))
        } else {
            mel * fSp
        }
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
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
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
