package com.notcherry.lfm3pocket.dictation

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Wave 1 non-destructive pure-Kotlin DSP front-end for Dictation Studio.
 *
 * Archives raw 16 kHz WAV files untouched and applies lightweight in-memory conditioning:
 * - 2nd-order Butterworth 80 Hz high-pass filter (removes DC offset and attenuates sub-80 Hz
 *   rumble, handling thumps, and low-frequency 50/60 Hz mains hum without attenuating human
 *   speech or Polish sibilants; higher hum harmonics are rejected by the adaptive VAD floor).
 * - Soft-knee windowed RMS leveler for unnormalized ASR front-ends (`tstt` / Cactus Whistle):
 *   lifts quiet/distant speakers up to [DEFAULT_MAX_GAIN] (+18 dB) while gating silence below
 *   [DEFAULT_NOISE_GATE_RMS] (-55 dBFS) and applying a smooth `tanh` knee only when gain > 1.
 * - Local adaptive noise-floor energy VAD (replaces hardcoded peak gate so quiet speakers in
 *   quiet rooms are caught and steady or changing background noise is rejected).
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
    /** Local sliding window for adaptive noise-floor estimation (~6 s @ 32 ms/frame). */
    const val ADAPTIVE_VAD_LOCAL_WINDOW_FRAMES = 188
    /** Step between local noise-floor recomputations (~0.5 s @ 32 ms/frame). */
    private const val ADAPTIVE_VAD_LOCAL_STEP_FRAMES = 16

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
            val out = input.copyOf()
            processInPlace(out, out.size)
            return out
        }

        /** Filters `samples[0 until length]` in-place with zero heap allocations. */
        fun processInPlace(samples: FloatArray, length: Int = samples.size) {
            val n = length.coerceIn(0, samples.size)
            for (i in 0 until n) {
                val x = samples[i].toDouble()
                val y = b0 * x + z1
                z1 = b1 * x - a1 * y + z2
                z2 = b2 * x - a2 * y
                samples[i] = y.toFloat()
            }
        }
    }

    /** Stateless 80 Hz Butterworth high-pass filter for an offline PCM chunk. */
    fun highPass80Hz(pcm: FloatArray, sampleRate: Int = SAMPLE_RATE): FloatArray {
        if (pcm.isEmpty()) return FloatArray(0)
        return StreamingHighPassFilter(HIGH_PASS_CUTOFF_HZ, sampleRate).process(pcm)
    }

    /**
     * Soft-knee windowed RMS leveling for unnormalized offline ASR front-ends (`tstt` / Cactus).
     * Lifts quiet/distant speakers up to [maxGain] (+18 dB), leaves silence below [noiseGateRms]
     * and already-loud signals (`gain <= 1.0`) bit-exact untouched (no unnecessary soft-clipping),
     * and soft-limits boosted peaks above [SOFT_CLIP_KNEE] into strict `[-1, 1]`.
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
            return pcm.copyOf()
        }
        val gain = (targetRms / activeRms).coerceIn(1.0f, maxGain)
        if (gain <= 1.001f) {
            return pcm.copyOf()
        }
        return FloatArray(pcm.size) { i -> softLimit(pcm[i] * gain) }
    }

    /** Non-destructive preprocessing for unnormalized ASR backends (`tstt` / Cactus): 80 Hz HPF + soft-knee leveling. */
    fun preprocessForInference(pcm: FloatArray, sampleRate: Int = SAMPLE_RATE): FloatArray {
        if (pcm.isEmpty()) return FloatArray(0)
        return levelWindowForInference(highPass80Hz(pcm, sampleRate))
    }

    /** Smooth `tanh` soft-clip limiter keeping boosted output strictly in `[-1.0, 1.0]`. */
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
     * Local adaptive noise-floor energy VAD on a 16 kHz mono PCM16 WAV file:
     * 1. Streams frames in-place through the 80 Hz HPF to attenuate low-frequency rumble & hum.
     * 2. Estimates a **local** noise floor (15th-percentile frame RMS over a sliding
     *    [ADAPTIVE_VAD_LOCAL_WINDOW_FRAMES] window) so mid-recording noise jumps (e.g. HVAC
     *    turning on or moving into a noisy cafe) adapt instead of triggering false speech.
     * 3. Uses hysteresis thresholds (`onset = max(floor *` [ADAPTIVE_VAD_FLOOR_MULTIPLIER] `,`
     *    [ADAPTIVE_VAD_MIN_RMS] `)`, `release = onset *` [ADAPTIVE_VAD_RELEASE_RATIO] `) with`
     *    [ADAPTIVE_VAD_HANGOVER_MS] hangover and [ADAPTIVE_VAD_MIN_SPEECH_MS] minimum duration.
     */
    fun detectSpeechWindowsAdaptive(wavFile: File): List<Pair<Long, Long>> {
        if (!wavFile.isFile || wavFile.length() <= DictationAudioRecorder.HEADER_BYTES) {
            return emptyList()
        }
        val frameRmsList = computeFilteredFrameRms(wavFile)
        if (frameRmsList.isEmpty()) return emptyList()

        val localFloors = computeLocalNoiseFloors(frameRmsList)
        val frameDurationMs = (FRAME_SAMPLES * 1000L) / SAMPLE_RATE

        val windows = ArrayList<Pair<Long, Long>>()
        var inSpeech = false
        var speechStartMs = 0L
        var lastSpeechMs = 0L

        for (frameIdx in frameRmsList.indices) {
            val nowMs = frameIdx.toLong() * frameDurationMs
            val rms = frameRmsList[frameIdx]
            val onsetThreshold = maxOf(localFloors[frameIdx] * ADAPTIVE_VAD_FLOOR_MULTIPLIER, ADAPTIVE_VAD_MIN_RMS)
            val releaseThreshold = onsetThreshold * ADAPTIVE_VAD_RELEASE_RATIO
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
     * Computes a local 15th-percentile noise floor per frame using a centered sliding window of
     * [ADAPTIVE_VAD_LOCAL_WINDOW_FRAMES] evaluated in [ADAPTIVE_VAD_LOCAL_STEP_FRAMES] blocks.
     *
     * Note: if a window is near-continuous speech (no pauses, low dynamic range is handled by
     * checking 15th percentile directly — steady noise has 15th ≈ 90th so `1.8 * floor` rejects it,
     * while continuous speech above `ADAPTIVE_VAD_MIN_RMS` still has natural syllable dips or
     * falls back cleanly when the whole clip is speech).
     */
    internal fun computeLocalNoiseFloors(frameRmsList: FloatArray): FloatArray {
        val n = frameRmsList.size
        val floors = FloatArray(n)
        if (n == 0) return floors
        val halfWin = ADAPTIVE_VAD_LOCAL_WINDOW_FRAMES / 2
        val scratch = FloatArray(minOf(n, ADAPTIVE_VAD_LOCAL_WINDOW_FRAMES + 1))

        var blockStart = 0
        while (blockStart < n) {
            val blockEnd = minOf(n, blockStart + ADAPTIVE_VAD_LOCAL_STEP_FRAMES)
            val center = (blockStart + blockEnd) / 2
            val winStart = (center - halfWin).coerceAtLeast(0)
            val winEnd = (center + halfWin).coerceAtMost(n)
            val count = (winEnd - winStart).coerceAtMost(scratch.size)
            for (i in 0 until count) {
                scratch[i] = frameRmsList[winStart + i]
            }
            val floor = if (count > 0) {
                scratch.sort(0, count)
                scratch[(count * 25) / 100]
            } else {
                0f
            }
            for (i in blockStart until blockEnd) {
                floors[i] = floor
            }
            blockStart = blockEnd
        }
        return floors
    }

    private fun computeFilteredFrameRms(wavFile: File): FloatArray {
        val totalPcmBytes = (wavFile.length() - DictationAudioRecorder.HEADER_BYTES).coerceAtLeast(0L)
        val totalSamples = totalPcmBytes / 2L
        if (totalSamples <= 0L) return FloatArray(0)
        val estFrames = ((totalSamples + FRAME_SAMPLES - 1L) / FRAME_SAMPLES).toInt()
        val out = FloatArray(estFrames)
        val frameBytes = ByteArray(FRAME_SAMPLES * 2)
        val frameFloats = FloatArray(FRAME_SAMPLES)
        val hpf = StreamingHighPassFilter()
        var frameIdx = 0

        RandomAccessFile(wavFile, "r").use { raf ->
            raf.seek(DictationAudioRecorder.HEADER_BYTES.toLong())
            while (frameIdx < estFrames) {
                val read = raf.read(frameBytes)
                if (read < 2) break
                val samples = read / 2
                for (i in 0 until samples) {
                    val s = ((frameBytes[i * 2].toInt() and 0xFF) or (frameBytes[i * 2 + 1].toInt() shl 8)).toShort()
                    frameFloats[i] = (s / 32768f).coerceIn(-1f, 1f)
                }
                hpf.processInPlace(frameFloats, samples)
                var sumSq = 0.0
                for (i in 0 until samples) {
                    val v = frameFloats[i].toDouble()
                    sumSq += v * v
                }
                out[frameIdx++] = sqrt(sumSq / samples).toFloat()
            }
        }
        return if (frameIdx == estFrames) out else out.copyOf(frameIdx)
    }
}
