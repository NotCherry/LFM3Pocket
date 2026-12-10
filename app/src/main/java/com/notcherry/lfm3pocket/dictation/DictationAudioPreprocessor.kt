package com.notcherry.lfm3pocket.dictation

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Wave 1 non-destructive pure-Kotlin DSP front-end for Dictation Studio.
 *
 * Archives raw 16 kHz WAV files untouched and applies lightweight in-memory conditioning
 * before segmentation, ASR, and voiceprint extraction:
 * - 2nd-order Butterworth 80 Hz high-pass filter (removes DC offset, 50/60 Hz hum, HVAC rumble,
 *   and handling thumps without attenuating human speech or Polish sibilants).
 * - Soft-knee windowed RMS leveler (lifts quiet/distant speakers up to +18 dB while gating
 *   silence below -55 dBFS and preventing digital clipping via a smooth `tanh` knee).
 * - Adaptive noise-floor energy VAD (replaces hardcoded `-33 dBFS` peak gate so quiet speakers
 *   in quiet rooms are caught and steady fan hum is rejected).
 */
object DictationAudioPreprocessor {
    const val SAMPLE_RATE = 16_000
    const val HIGH_PASS_CUTOFF_HZ = 80.0
    const val FRAME_SAMPLES = 512 // 32 ms @ 16 kHz
    const val DEFAULT_TARGET_RMS = 0.10f // -20 dBFS
    const val DEFAULT_MAX_GAIN = 8.0f // +18 dB max quiet-speaker lift
    const val DEFAULT_NOISE_GATE_RMS = 0.0018f // -55 dBFS silence gate
    const val SOFT_CLIP_KNEE = 0.85f
    const val ADAPTIVE_VAD_MIN_RMS = 0.004f // -48 dBFS absolute floor
    const val ADAPTIVE_VAD_FLOOR_MULTIPLIER = 1.8f
    const val ADAPTIVE_VAD_RELEASE_RATIO = 0.70f
    const val ADAPTIVE_VAD_HANGOVER_MS = 650L
    const val ADAPTIVE_VAD_MIN_SPEECH_MS = 250L

    /**
     * Stateful 2nd-order Butterworth high-pass biquad (Direct Form II Transposed, `Double` state).
     * Suitable for both streaming live audio chunks and stateless offline chunk processing.
     */
    class StreamingHighPassFilter(
        cutoffHz: Double = HIGH_PASS_CUTOFF_HZ,
        sampleRate: Int = SAMPLE_RATE,
    ) {
        private val b0: Double
        private val b1: Double
        private val b2: Double
        private val a1: Double
        private val a2: Double
        private var z1: Double = 0.0
        private var z2: Double = 0.0

        init {
            require(sampleRate > 0 && cutoffHz > 0.0 && cutoffHz < sampleRate / 2.0) {
                "Invalid HPF parameters: cutoffHz=$cutoffHz, sampleRate=$sampleRate"
            }
            val omega = 2.0 * PI * cutoffHz / sampleRate.toDouble()
            val cosW = cos(omega)
            val sinW = sin(omega)
            val alpha = sinW / sqrt(2.0) // Butterworth Q = 1 / sqrt(2)
            val a0 = 1.0 + alpha
            b0 = ((1.0 + cosW) / 2.0) / a0
            b1 = -(1.0 + cosW) / a0
            b2 = ((1.0 + cosW) / 2.0) / a0
            a1 = (-2.0 * cosW) / a0
            a2 = (1.0 - alpha) / a0
        }

        fun reset() {
            z1 = 0.0
            z2 = 0.0
        }

        fun process(input: FloatArray): FloatArray {
            if (input.isEmpty()) return FloatArray(0)
            val out = FloatArray(input.size)
            for (i in input.indices) {
                val x = input[i].toDouble()
                val y = b0 * x + z1
                z1 = b1 * x - a1 * y + z2
                z2 = b2 * x - a2 * y
                out[i] = y.toFloat()
            }
            return out
        }
    }

    /**
     * Stateful soft-knee RMS leveler with fast-attack / slow-release gain smoothing for
     * continuous live streaming chunks (Wave 2).
     */
    class StreamingRmsLeveler(
        private val targetRms: Float = DEFAULT_TARGET_RMS,
        private val maxGain: Float = DEFAULT_MAX_GAIN,
        private val noiseGateRms: Float = DEFAULT_NOISE_GATE_RMS,
        private val attackAlpha: Float = 0.25f,
        private val releaseAlpha: Float = 0.05f,
    ) {
        private var currentGain: Float = 1.0f

        fun reset() {
            currentGain = 1.0f
        }

        fun process(input: FloatArray): FloatArray {
            if (input.isEmpty()) return FloatArray(0)
            val activeRms = computeActiveRms(input)
            val desiredGain = if (activeRms < noiseGateRms) {
                1.0f
            } else {
                (targetRms / activeRms).coerceIn(1.0f, maxGain)
            }
            val alpha = if (desiredGain < currentGain) attackAlpha else releaseAlpha
            currentGain += alpha * (desiredGain - currentGain)
            val g = currentGain
            return FloatArray(input.size) { i -> softLimit(input[i] * g) }
        }
    }

    /** Stateless 80 Hz Butterworth high-pass filter for an offline PCM chunk. */
    fun highPass80Hz(pcm: FloatArray, sampleRate: Int = SAMPLE_RATE): FloatArray {
        if (pcm.isEmpty()) return FloatArray(0)
        return StreamingHighPassFilter(HIGH_PASS_CUTOFF_HZ, sampleRate).process(pcm)
    }

    /**
     * Soft-knee windowed RMS leveling for offline ASR and Pyannote segmentation chunks.
     * Lifts quiet/distant speakers up to [maxGain] (+18 dB), leaves silence below [noiseGateRms]
     * untouched, and soft-limits peaks above [SOFT_CLIP_KNEE] into strict `[-1, 1]`.
     */
    fun levelWindowForInference(
        pcm: FloatArray,
        targetRms: Float = DEFAULT_TARGET_RMS,
        maxGain: Float = DEFAULT_MAX_GAIN,
        noiseGateRms: Float = DEFAULT_NOISE_GATE_RMS,
    ): FloatArray {
        if (pcm.isEmpty()) return FloatArray(0)
        val activeRms = computeActiveRms(pcm)
        if (activeRms < noiseGateRms) {
            return FloatArray(pcm.size) { i -> softLimit(pcm[i]) }
        }
        val gain = (targetRms / activeRms).coerceIn(1.0f, maxGain)
        return FloatArray(pcm.size) { i -> softLimit(pcm[i] * gain) }
    }

    /** Non-destructive preprocessing for ASR & Pyannote segmentation (80 Hz HPF + soft-knee leveling). */
    fun preprocessForInference(pcm: FloatArray, sampleRate: Int = SAMPLE_RATE): FloatArray {
        if (pcm.isEmpty()) return FloatArray(0)
        return levelWindowForInference(highPass80Hz(pcm, sampleRate))
    }

    /**
     * Non-destructive preprocessing for speaker voiceprint embeddings (80 Hz HPF only — avoids
     * nonlinear soft-clipping distortion so vocal-tract timbre and enrolled voiceprints stay stable).
     */
    fun preprocessForVoiceprint(pcm: FloatArray, sampleRate: Int = SAMPLE_RATE): FloatArray =
        highPass80Hz(pcm, sampleRate)

    /** Smooth `tanh` soft-clip limiter keeping output strictly in `[-1.0, 1.0]`. */
    internal fun softLimit(x: Float): Float {
        val ax = abs(x)
        if (ax <= SOFT_CLIP_KNEE) return x
        val headroom = 1.0f - SOFT_CLIP_KNEE
        val compressed = SOFT_CLIP_KNEE + headroom * tanh(((ax - SOFT_CLIP_KNEE) / headroom).toDouble()).toFloat()
        return if (x >= 0f) compressed else -compressed
    }

    /** Computes mean RMS over the top 50% loudest 32 ms frames so pauses don't skew gain. */
    internal fun computeActiveRms(pcm: FloatArray): Float {
        if (pcm.isEmpty()) return 0f
        val numFrames = (pcm.size + FRAME_SAMPLES - 1) / FRAME_SAMPLES
        val frameRms = FloatArray(numFrames)
        for (f in 0 until numFrames) {
            val start = f * FRAME_SAMPLES
            val end = minOf(pcm.size, start + FRAME_SAMPLES)
            var sumSq = 0.0
            for (i in start until end) {
                val s = pcm[i].toDouble()
                sumSq += s * s
            }
            frameRms[f] = sqrt(sumSq / (end - start).coerceAtLeast(1)).toFloat()
        }
        frameRms.sort()
        val halfStart = numFrames / 2
        var sum = 0.0
        var count = 0
        for (i in halfStart until numFrames) {
            sum += frameRms[i].toDouble()
            count++
        }
        return if (count > 0) (sum / count).toFloat() else 0f
    }

    /**
     * Adaptive noise-floor energy VAD on a 16 kHz mono PCM16 WAV file:
     * 1. Streams frames through the 80 Hz HPF to reject mains hum & rumble.
     * 2. Estimates recording noise floor (15th percentile frame RMS).
     * 3. Uses hysteresis thresholds (`onset = max(3 * floor, -48 dBFS)`, `release = 0.65 * onset`)
     *    so quiet/distant speakers are detected while steady background hum is ignored.
     */
    fun detectSpeechWindowsAdaptive(wavFile: File): List<Pair<Long, Long>> {
        if (!wavFile.isFile || wavFile.length() <= DictationAudioRecorder.HEADER_BYTES) {
            return emptyList()
        }
        val frameRmsList = computeFilteredFrameRms(wavFile)
        if (frameRmsList.isEmpty()) return emptyList()

        val sortedNonZero = frameRmsList.filter { it > 1e-6f }.sorted()
        val noiseFloor = if (sortedNonZero.isNotEmpty()) {
            sortedNonZero[(sortedNonZero.size * 15) / 100]
        } else {
            0f
        }
        val onsetThreshold = maxOf(noiseFloor * ADAPTIVE_VAD_FLOOR_MULTIPLIER, ADAPTIVE_VAD_MIN_RMS)
        val releaseThreshold = onsetThreshold * ADAPTIVE_VAD_RELEASE_RATIO
        val frameDurationMs = (FRAME_SAMPLES * 1000L) / SAMPLE_RATE

        val windows = ArrayList<Pair<Long, Long>>()
        var inSpeech = false
        var speechStartMs = 0L
        var lastSpeechMs = 0L

        for (frameIdx in frameRmsList.indices) {
            val nowMs = frameIdx.toLong() * frameDurationMs
            val rms = frameRmsList[frameIdx]
            val active = if (inSpeech) rms >= releaseThreshold else rms >= onsetThreshold
            if (active) {
                if (!inSpeech) {
                    inSpeech = true
                    speechStartMs = nowMs
                }
                lastSpeechMs = nowMs + frameDurationMs
            } else if (inSpeech && (nowMs - lastSpeechMs) >= ADAPTIVE_VAD_HANGOVER_MS) {
                if (lastSpeechMs - speechStartMs >= ADAPTIVE_VAD_MIN_SPEECH_MS) {
                    windows.add(speechStartMs to lastSpeechMs)
                }
                inSpeech = false
            }
        }
        if (inSpeech && (lastSpeechMs - speechStartMs) >= ADAPTIVE_VAD_MIN_SPEECH_MS) {
            windows.add(speechStartMs to lastSpeechMs)
        }
        return windows
    }

    /**
     * Estimates recording SNR in dB (90th-percentile speech RMS vs. 15th-percentile noise floor)
     * after 80 Hz high-pass filtering.
     */
    fun estimateSnrDb(wavFile: File): Float {
        val frameRmsList = computeFilteredFrameRms(wavFile)
        val nonZero = frameRmsList.filter { it > 1e-6f }.sorted()
        if (nonZero.size < 4) return 0f
        val floor = nonZero[(nonZero.size * 15) / 100].toDouble()
        val peak = nonZero[(nonZero.size * 90) / 100].toDouble()
        return (20.0 * log10((peak + 1e-6) / (floor + 1e-6))).toFloat()
    }

    private fun computeFilteredFrameRms(wavFile: File): FloatArray {
        val totalPcmBytes = (wavFile.length() - DictationAudioRecorder.HEADER_BYTES).coerceAtLeast(0L)
        val totalSamples = totalPcmBytes / 2L
        if (totalSamples <= 0L) return FloatArray(0)
        val estFrames = ((totalSamples + FRAME_SAMPLES - 1L) / FRAME_SAMPLES).toInt()
        val out = FloatArray(estFrames)
        val frameBytes = ByteArray(FRAME_SAMPLES * 2)
        val hpf = StreamingHighPassFilter()
        var frameIdx = 0

        RandomAccessFile(wavFile, "r").use { raf ->
            raf.seek(DictationAudioRecorder.HEADER_BYTES.toLong())
            while (frameIdx < estFrames) {
                val read = raf.read(frameBytes)
                if (read < 2) break
                val samples = read / 2
                val raw = FloatArray(samples) { i ->
                    val s = ((frameBytes[i * 2].toInt() and 0xFF) or (frameBytes[i * 2 + 1].toInt() shl 8)).toShort()
                    (s / 32768f).coerceIn(-1f, 1f)
                }
                val filtered = hpf.process(raw)
                var sumSq = 0.0
                for (v in filtered) sumSq += (v * v).toDouble()
                out[frameIdx++] = sqrt(sumSq / samples).toFloat()
            }
        }
        return if (frameIdx == estFrames) out else out.copyOf(frameIdx)
    }
}
