package com.notcherry.lfm3pocket.dictation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-device `pyannote/segmentation-3.0` ONNX runner executing directly on Hanami's bundled
 * `onnxruntime-android:1.23.2` (ADR 0066).
 *
 * Streams 16 kHz mono PCM16 WAV audio in 10.0 s windows (`160,000` samples) with 5.0 s hop
 * and decodes the 7-class powerset output `[1, 589, 7]` into per-frame local speaker masks
 * (`s0`, `s1`, `s2`), overlap flags (`s0+s1`, `s0+s2`, `s1+s2`), and clean non-overlapping
 * speech intervals suitable for neural speaker embedding extraction.
 */
class PyannoteSegmentationEngine private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    val windowSamples: Int,
    val frameShiftSamples: Int,
    val receptiveFieldSamples: Int,
) : AutoCloseable {

    companion object {
        const val SAMPLE_RATE = 16_000
        const val DEFAULT_WINDOW_SAMPLES = 160_000 // 10.0 s @ 16 kHz
        const val DEFAULT_HOP_SAMPLES = 80_000 // 5.0 s @ 16 kHz (50% overlap)
        const val DEFAULT_FRAME_SHIFT_SAMPLES = 270 // 16.875 ms @ 16 kHz
        const val DEFAULT_RECEPTIVE_FIELD_SAMPLES = 991
        const val NUM_LOCAL_SPEAKERS = 3
        const val NUM_POWERSET_CLASSES = 7

        /**
         * Powerset class -> bitmask of active local speakers (`bit 0 = s0, bit 1 = s1, bit 2 = s2`).
         * Matches `pyannote/segmentation-3.0`: `{∅, s0, s1, s2, s0+s1, s0+s2, s1+s2}`.
         */
        internal val POWERSET_MASKS = intArrayOf(
            0b000, // 0: silence
            0b001, // 1: s0
            0b010, // 2: s1
            0b100, // 3: s2
            0b011, // 4: s0 + s1
            0b101, // 5: s0 + s2
            0b110, // 6: s1 + s2
        )

        fun open(
            modelFile: File,
            numThreads: Int = 2,
        ): PyannoteSegmentationEngine {
            require(modelFile.isFile) { "Pyannote segmentation ONNX file not found: ${modelFile.absolutePath}" }
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(numThreads.coerceIn(1, 4))
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            }
            return try {
                val session = env.createSession(modelFile.absolutePath, opts)
                val meta = session.metadata.customMetadata
                val winSamples = meta["window_size"]?.toIntOrNull()?.takeIf { it > 0 }
                    ?: DEFAULT_WINDOW_SAMPLES
                val shiftSamples = meta["receptive_field_shift"]?.toIntOrNull()?.takeIf { it > 0 }
                    ?: DEFAULT_FRAME_SHIFT_SAMPLES
                val rfSamples = meta["receptive_field_size"]?.toIntOrNull()?.takeIf { it > 0 }
                    ?: DEFAULT_RECEPTIVE_FIELD_SAMPLES
                PyannoteSegmentationEngine(env, session, winSamples, shiftSamples, rfSamples)
            } finally {
                try {
                    opts.close()
                } catch (_: Throwable) {
                }
            }
        }

        /**
         * Decodes flattened `[numFrames, 7]` powerset log-probabilities into a [SegmentationWindow]
         * containing per-frame active local speaker masks, overlap flags, and clean single-speaker
         * spans for each local speaker `0..2`.
         */
        internal fun decodePowersetWindow(
            logits: FloatArray,
            numFrames: Int,
            windowStartMs: Long,
            validDurationMs: Long,
            frameShiftSamples: Int = DEFAULT_FRAME_SHIFT_SAMPLES,
            receptiveFieldSamples: Int = DEFAULT_RECEPTIVE_FIELD_SAMPLES,
            sampleRate: Int = SAMPLE_RATE,
        ): SegmentationWindow {
            require(numFrames >= 0) { "numFrames must be >= 0" }
            require(logits.size >= numFrames * NUM_POWERSET_CLASSES) {
                "Unexpected powerset logits size ${logits.size} for $numFrames frames"
            }

            val frameDurationMs = (frameShiftSamples.toDouble() * 1000.0) / sampleRate.toDouble()
            // Center of SincNet receptive field (rf / 2 ≈ 30.97 ms) avoids systematic ~31 ms early shift.
            val frameCenterOffsetMs = (receptiveFieldSamples.toDouble() * 500.0) / sampleRate.toDouble()
            val frameMasks = IntArray(numFrames)
            val cleanSpansByLocal = Array(NUM_LOCAL_SPEAKERS) { ArrayList<Pair<Long, Long>>() }
            val activeSpansByLocal = Array(NUM_LOCAL_SPEAKERS) { ArrayList<Pair<Long, Long>>() }

            val validEndMs = windowStartMs + validDurationMs.coerceAtLeast(0L)
            val cleanStart = LongArray(NUM_LOCAL_SPEAKERS) { -1L }
            val activeStart = LongArray(NUM_LOCAL_SPEAKERS) { -1L }

            for (f in 0 until numFrames) {
                val frameCenterMs = windowStartMs + (f * frameDurationMs + frameCenterOffsetMs).toLong()
                if (frameCenterMs >= validEndMs) {
                    frameMasks[f] = 0
                    continue
                }
                val base = f * NUM_POWERSET_CLASSES
                var bestClass = 0
                var bestVal = logits[base]
                for (c in 1 until NUM_POWERSET_CLASSES) {
                    val v = logits[base + c]
                    if (v > bestVal) {
                        bestVal = v
                        bestClass = c
                    }
                }
                val mask = POWERSET_MASKS[bestClass]
                frameMasks[f] = mask
                val isSingle = bestClass in 1..3

                for (spk in 0 until NUM_LOCAL_SPEAKERS) {
                    val bit = 1 shl spk
                    val isActive = (mask and bit) != 0
                    val isClean = isSingle && isActive

                    if (isClean) {
                        if (cleanStart[spk] < 0L) cleanStart[spk] = frameCenterMs
                    } else if (cleanStart[spk] >= 0L) {
                        val endMs = frameCenterMs.coerceAtMost(validEndMs)
                        if (endMs > cleanStart[spk]) cleanSpansByLocal[spk].add(cleanStart[spk] to endMs)
                        cleanStart[spk] = -1L
                    }

                    if (isActive) {
                        if (activeStart[spk] < 0L) activeStart[spk] = frameCenterMs
                    } else if (activeStart[spk] >= 0L) {
                        val endMs = frameCenterMs.coerceAtMost(validEndMs)
                        if (endMs > activeStart[spk]) activeSpansByLocal[spk].add(activeStart[spk] to endMs)
                        activeStart[spk] = -1L
                    }
                }
            }

            // Close any spans active at the end of the valid window
            for (spk in 0 until NUM_LOCAL_SPEAKERS) {
                if (cleanStart[spk] >= 0L && validEndMs > cleanStart[spk]) {
                    cleanSpansByLocal[spk].add(cleanStart[spk] to validEndMs)
                }
                if (activeStart[spk] >= 0L && validEndMs > activeStart[spk]) {
                    activeSpansByLocal[spk].add(activeStart[spk] to validEndMs)
                }
            }

            return SegmentationWindow(
                windowStartMs = windowStartMs,
                validEndMs = validEndMs,
                frameDurationMs = frameDurationMs,
                frameCenterOffsetMs = frameCenterOffsetMs,
                frameMasks = frameMasks,
                cleanSpansByLocal = cleanSpansByLocal,
                activeSpansByLocal = activeSpansByLocal,
            )
        }
    }

    data class SegmentationWindow(
        val windowStartMs: Long,
        val validEndMs: Long,
        val frameDurationMs: Double,
        val frameCenterOffsetMs: Double = (DEFAULT_RECEPTIVE_FIELD_SAMPLES.toDouble() * 500.0) / SAMPLE_RATE.toDouble(),
        /** Per-frame bitmask (`bit 0 = s0, bit 1 = s1, bit 2 = s2`). Two bits set => overlap. */
        val frameMasks: IntArray,
        val cleanSpansByLocal: Array<ArrayList<Pair<Long, Long>>>,
        val activeSpansByLocal: Array<ArrayList<Pair<Long, Long>>>,
    ) {
        fun cleanDurationMs(localSpeaker: Int): Long =
            cleanSpansByLocal[localSpeaker].sumOf { (s, e) -> (e - s).coerceAtLeast(0L) }

        fun activeDurationMs(localSpeaker: Int): Long =
            activeSpansByLocal[localSpeaker].sumOf { (s, e) -> (e - s).coerceAtLeast(0L) }
    }

    private val inputName: String = session.inputNames.firstOrNull() ?: "x"

    /**
     * Runs sliding-window segmentation across [wavFile] (10 s windows, 5 s hop) without
     * loading the entire recording into memory.
     */
    fun segmentWav(
        wavFile: File,
        cancelled: AtomicBoolean,
        hopSamples: Int = DEFAULT_HOP_SAMPLES,
    ): List<SegmentationWindow> {
        if (cancelled.get() || !wavFile.isFile || wavFile.length() <= DictationAudioRecorder.HEADER_BYTES) {
            return emptyList()
        }
        val totalSamples = (wavFile.length() - DictationAudioRecorder.HEADER_BYTES) / 2L
        val totalDurationMs = (totalSamples * 1000L) / SAMPLE_RATE
        if (totalDurationMs <= 0L) return emptyList()

        val windowMs = (windowSamples.toLong() * 1000L) / SAMPLE_RATE
        val hopMs = (hopSamples.toLong() * 1000L) / SAMPLE_RATE
        val windows = ArrayList<SegmentationWindow>()
        val inputBuf = FloatArray(windowSamples)
        val shape = longArrayOf(1L, 1L, windowSamples.toLong())

        var startMs = 0L
        while (startMs < totalDurationMs) {
            if (cancelled.get()) return emptyList()
            val endMs = minOf(startMs + windowMs, totalDurationMs)
            val validDurationMs = (endMs - startMs).coerceAtLeast(0L)
            if (validDurationMs < 100L && windows.isNotEmpty()) break

            val rawChunk = WavWaveformAndSegmentEngine.readPcm16RangeAsFloat(wavFile, startMs, endMs)
            val chunk = DictationAudioPreprocessor.preprocessForInference(rawChunk)
            inputBuf.fill(0f)
            val copyLen = minOf(chunk.size, windowSamples)
            System.arraycopy(chunk, 0, inputBuf, 0, copyLen)

            val logits: FloatArray
            val numFrames: Int
            OnnxTensor.createTensor(env, FloatBuffer.wrap(inputBuf), shape).use { inTensor ->
                session.run(mapOf(inputName to inTensor)).use { res ->
                    val outTensor = res[0] as OnnxTensor
                    val outShape = outTensor.info.shape
                    numFrames = outShape[1].toInt()
                    val fb = outTensor.floatBuffer
                    logits = FloatArray(fb.remaining())
                    fb.get(logits)
                }
            }

            windows.add(
                decodePowersetWindow(
                    logits = logits,
                    numFrames = numFrames,
                    windowStartMs = startMs,
                    validDurationMs = validDurationMs,
                    frameShiftSamples = frameShiftSamples,
                    receptiveFieldSamples = receptiveFieldSamples,
                ),
            )

            if (endMs >= totalDurationMs) break
            startMs += hopMs
        }
        return windows
    }

    override fun close() {
        try {
            session.close()
        } catch (_: Throwable) {
        }
    }
}
