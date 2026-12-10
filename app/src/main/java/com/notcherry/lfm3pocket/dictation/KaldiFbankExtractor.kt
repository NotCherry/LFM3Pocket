package com.notcherry.lfm3pocket.dictation

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/**
 * Pure-Kotlin 80-bin Kaldi-compatible log-mel filterbank extractor (`compute-fbank-feats` /
 * `kaldi-native-fbank` with `dither=0`, `snip_edges=true`, `window=povey`, `preemph=0.97`,
 * per-frame DC offset removal, 512-point power spectrum, 80 HTK triangular mel bins from
 * 20 Hz to 8000 Hz, and optional per-bin global mean subtraction `global-mean` CMN).
 *
 * Produces flattened `[frameCount, 80]` row-major features matching `3dspeaker` CAM++ and
 * `wespeaker` ONNX speaker-embedding models (ADR 0066).
 */
object KaldiFbankExtractor {
    const val SAMPLE_RATE = 16_000
    const val NUM_MEL_BINS = 80
    const val FRAME_LENGTH = 400 // 25 ms @ 16 kHz
    const val FRAME_SHIFT = 160 // 10 ms @ 16 kHz
    const val N_FFT = 512
    private const val PREEMPH = 0.97
    private const val LOW_FREQ_HZ = 20.0
    private const val HIGH_FREQ_HZ = 8_000.0
    private const val ENERGY_FLOOR = 1.1920929e-7 // IEEE-754 float32 epsilon (Kaldi FLT_EPSILON)

    private val poveyWindow: DoubleArray by lazy {
        // Kaldi Povey window: (0.5 - 0.5 * cos(2*pi*n / (N - 1)))^0.85
        val denom = (FRAME_LENGTH - 1).toDouble()
        DoubleArray(FRAME_LENGTH) { n ->
            val hann = 0.5 - 0.5 * cos(2.0 * PI * n / denom)
            hann.coerceAtLeast(0.0).pow(0.85)
        }
    }

    private val melFilterbank: Array<FloatArray> by lazy { buildKaldiMelFilterbank() }

    data class Features(
        /** Row-major `[frameCount, NUM_MEL_BINS]` float array for ONNX `[1, T, 80]` input. */
        val data: FloatArray,
        val frameCount: Int,
    )

    /**
     * Extracts `[T, 80]` Kaldi Fbank features from 16 kHz mono PCM floats in `[-1, 1]`.
     *
     * @param scaleToPcm16 If `true`, scales samples by `32768.0` before framing (for models with
     *   `normalize_samples=0`). For `3dspeaker` CAM++ (`normalize_samples=1`), keep `false`.
     * @param subtractGlobalMean If `true`, subtracts each mel bin's mean across all frames
     *   (`feature_normalize_type=global-mean`).
     */
    fun extract(
        pcm16kMono: FloatArray,
        scaleToPcm16: Boolean = false,
        subtractGlobalMean: Boolean = true,
    ): Features {
        if (pcm16kMono.size < FRAME_LENGTH) return Features(FloatArray(0), 0)

        val frameCount = 1 + (pcm16kMono.size - FRAME_LENGTH) / FRAME_SHIFT
        if (frameCount <= 0) return Features(FloatArray(0), 0)

        val out = FloatArray(frameCount * NUM_MEL_BINS)
        val real = DoubleArray(N_FFT)
        val imag = DoubleArray(N_FFT)
        val power = DoubleArray(N_FFT / 2 + 1)
        val frameBuf = DoubleArray(FRAME_LENGTH)
        val window = poveyWindow
        val filters = melFilterbank
        val scale = if (scaleToPcm16) 32768.0 else 1.0

        for (t in 0 until frameCount) {
            val start = t * FRAME_SHIFT

            // 1. Copy frame & remove DC offset (Kaldi remove_dc_offset = true)
            var sum = 0.0
            for (n in 0 until FRAME_LENGTH) {
                val s = pcm16kMono[start + n].toDouble() * scale
                frameBuf[n] = s
                sum += s
            }
            val mean = sum / FRAME_LENGTH
            for (n in 0 until FRAME_LENGTH) {
                frameBuf[n] -= mean
            }

            // 2. Pre-emphasis (Kaldi: x[0] -= 0.97 * x[0]; x[n] -= 0.97 * x[n-1]) + Povey window
            real.fill(0.0)
            imag.fill(0.0)
            real[0] = (frameBuf[0] * (1.0 - PREEMPH)) * window[0]
            for (n in 1 until FRAME_LENGTH) {
                val pre = frameBuf[n] - PREEMPH * frameBuf[n - 1]
                real[n] = pre * window[n]
            }

            // 3. 512-point FFT -> power spectrum
            fftRadix2(real, imag)
            for (k in 0..N_FFT / 2) {
                power[k] = real[k] * real[k] + imag[k] * imag[k]
            }

            // 4. 80 HTK triangular mel bins -> natural log energy
            val rowOff = t * NUM_MEL_BINS
            for (m in 0 until NUM_MEL_BINS) {
                val w = filters[m]
                var energy = 0.0
                for (k in 0..N_FFT / 2) {
                    val wk = w[k]
                    if (wk != 0f) energy += wk * power[k]
                }
                out[rowOff + m] = ln(maxOf(energy, ENERGY_FLOOR)).toFloat()
            }
        }

        // 5. Global Cepstral Mean Normalization (per-bin mean subtraction over time)
        if (subtractGlobalMean && frameCount > 0) {
            val binMean = DoubleArray(NUM_MEL_BINS)
            for (t in 0 until frameCount) {
                val rowOff = t * NUM_MEL_BINS
                for (m in 0 until NUM_MEL_BINS) {
                    binMean[m] += out[rowOff + m].toDouble()
                }
            }
            for (m in 0 until NUM_MEL_BINS) {
                binMean[m] /= frameCount.toDouble()
            }
            for (t in 0 until frameCount) {
                val rowOff = t * NUM_MEL_BINS
                for (m in 0 until NUM_MEL_BINS) {
                    out[rowOff + m] = (out[rowOff + m].toDouble() - binMean[m]).toFloat()
                }
            }
        }

        return Features(data = out, frameCount = frameCount)
    }

    private fun buildKaldiMelFilterbank(): Array<FloatArray> {
        val nFreqs = N_FFT / 2 + 1
        val fftBinWidth = SAMPLE_RATE.toDouble() / N_FFT
        val melLow = hzToKaldiMel(LOW_FREQ_HZ)
        val melHigh = hzToKaldiMel(HIGH_FREQ_HZ)
        val melDelta = (melHigh - melLow) / (NUM_MEL_BINS + 1)

        return Array(NUM_MEL_BINS) { bin ->
            val leftMel = melLow + bin * melDelta
            val centerMel = melLow + (bin + 1) * melDelta
            val rightMel = melLow + (bin + 2) * melDelta
            FloatArray(nFreqs) { k ->
                val freq = k * fftBinWidth
                val mel = hzToKaldiMel(freq)
                val up = (mel - leftMel) / (centerMel - leftMel)
                val down = (rightMel - mel) / (rightMel - centerMel)
                val w = minOf(up, down)
                if (w > 0.0) w.toFloat() else 0f
            }
        }
    }

    private fun hzToKaldiMel(freqHz: Double): Double = 1127.0 * ln(1.0 + freqHz / 700.0)

    internal fun kaldiMelToHz(mel: Double): Double = 700.0 * (exp(mel / 1127.0) - 1.0)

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
