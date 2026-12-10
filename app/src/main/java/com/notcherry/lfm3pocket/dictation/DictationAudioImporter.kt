package com.notcherry.lfm3pocket.dictation

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Decodes external audio files (WAV, M4A, MP3, OGG, AAC, FLAC) selected via SAF
 * using Android's built-in [MediaExtractor] and [MediaCodec], converting to canonical
 * 16 kHz mono PCM16 WAV via a stateful anti-aliased [StreamingPcmResampler] (ADR 0064).
 *
 * Enforces:
 * - Free-space check before decoding,
 * - Hard 2-hour duration cap ([MAX_IMPORT_SAMPLES]),
 * - Cooperative cancellation via [AtomicBoolean] and decoder EOS watchdog,
 * - Explicit `KEY_PCM_ENCODING` support (PCM16, PCM_FLOAT, PCM_8BIT),
 * - Partial WAV deletion on any error or cancellation.
 */
object DictationAudioImporter {
    const val TARGET_SAMPLE_RATE = DictationAudioRecorder.SAMPLE_RATE
    const val MAX_IMPORT_DURATION_SEC = 7_200L // 2 hours
    const val MAX_IMPORT_SAMPLES = TARGET_SAMPLE_RATE.toLong() * MAX_IMPORT_DURATION_SEC
    const val MIN_FREE_SPACE_BYTES = 32L * 1024L * 1024L // 32 MB floor
    const val MAX_ESTIMATED_WAV_BYTES = MAX_IMPORT_SAMPLES * 2L + 16L * 1024L * 1024L
    private const val DECODE_TIMEOUT_US = 10_000L
    private const val MAX_IDLE_ITERATIONS = 500

    data class ImportResult(
        val wavFile: File,
        val displayTitle: String,
        val durationMs: Long,
        val totalSamples: Long,
        val truncated: Boolean,
    )

    /**
     * Stateful streaming mono resampler with a 2nd-order Butterworth anti-aliasing
     * low-pass filter when downsampling (`srcSampleRate > targetSampleRate`).
     *
     * Carries filter delay lines, fractional phase, and the previous filtered sample
     * across arbitrary decoder buffer boundaries so output duration stays exact
     * (`N * targetRate / srcRate ± 1`) with zero boundary clicks.
     */
    internal class StreamingPcmResampler(
        private val srcSampleRate: Int,
        private val targetSampleRate: Int = TARGET_SAMPLE_RATE,
    ) {
        private val ratio: Double = srcSampleRate.toDouble() / targetSampleRate.toDouble()
        private val useLowPass: Boolean = srcSampleRate > targetSampleRate

        // 2nd-order Butterworth biquad coefficients (Direct Form II Transposed)
        private val b0: Double
        private val b1: Double
        private val b2: Double
        private val a1: Double
        private val a2: Double
        private var z1: Double = 0.0
        private var z2: Double = 0.0

        // Streaming interpolation state across buffers
        private var hasPrev: Boolean = false
        private var prevSample: Float = 0f
        private var nextOutPos: Double = 0.0 // position relative to current buffer's index 0

        init {
            require(srcSampleRate > 0 && targetSampleRate > 0) {
                "Sample rates must be positive ($srcSampleRate -> $targetSampleRate)"
            }
            if (useLowPass) {
                // Cutoff at 0.44 * targetSampleRate (~7,040 Hz for 16 kHz output)
                val fc = 0.44 * targetSampleRate.toDouble()
                val omega = 2.0 * PI * fc / srcSampleRate.toDouble()
                val cosW = cos(omega)
                val sinW = sin(omega)
                val alpha = sinW / sqrt(2.0) // Q = 1 / sqrt(2) (Butterworth)
                val a0 = 1.0 + alpha
                b0 = ((1.0 - cosW) / 2.0) / a0
                b1 = (1.0 - cosW) / a0
                b2 = ((1.0 - cosW) / 2.0) / a0
                a1 = (-2.0 * cosW) / a0
                a2 = (1.0 - alpha) / a0
            } else {
                b0 = 1.0
                b1 = 0.0
                b2 = 0.0
                a1 = 0.0
                a2 = 0.0
            }
        }

        fun process(monoInput: FloatArray): ShortArray {
            if (monoInput.isEmpty()) return ShortArray(0)

            val filtered = if (useLowPass) {
                FloatArray(monoInput.size) { i ->
                    val x = monoInput[i].toDouble()
                    val y = b0 * x + z1
                    z1 = b1 * x - a1 * y + z2
                    z2 = b2 * x - a2 * y
                    y.toFloat()
                }
            } else {
                monoInput
            }

            if (srcSampleRate == targetSampleRate) {
                prevSample = filtered[filtered.size - 1]
                hasPrev = true
                return ShortArray(filtered.size) { i -> clampToShort(filtered[i]) }
            }

            val estCapacity = ((filtered.size / ratio).toInt() + 4).coerceAtLeast(4)
            val out = ShortArray(estCapacity)
            var outLen = 0
            val n = filtered.size

            // Sample index -1 refers to prevSample from the preceding buffer;
            // valid interpolation interval is [-1, n - 1] when hasPrev, or [0, n - 1] on first buffer.
            var pos = nextOutPos
            while (pos <= (n - 1).toDouble()) {
                val sample = if (pos < 0.0) {
                    val frac = (pos + 1.0).toFloat()
                    prevSample + (filtered[0] - prevSample) * frac
                } else {
                    val idx0 = pos.toInt()
                    val frac = (pos - idx0).toFloat()
                    if (idx0 + 1 < n) {
                        filtered[idx0] + (filtered[idx0 + 1] - filtered[idx0]) * frac
                    } else {
                        filtered[idx0]
                    }
                }
                if (outLen == out.size) {
                    // Rare growth fallback
                    val grown = out.copyOf(out.size * 2)
                    grown[outLen++] = clampToShort(sample)
                    pos += ratio
                    return finishResample(grown, outLen, pos, filtered)
                }
                out[outLen++] = clampToShort(sample)
                pos += ratio
            }

            nextOutPos = pos - n.toDouble()
            prevSample = filtered[n - 1]
            hasPrev = true
            return if (outLen == out.size) out else out.copyOf(outLen)
        }

        private fun finishResample(
            initialBuf: ShortArray,
            initialLen: Int,
            startPos: Double,
            filtered: FloatArray,
        ): ShortArray {
            var buf = initialBuf
            var outLen = initialLen
            var pos = startPos
            val n = filtered.size
            while (pos <= (n - 1).toDouble()) {
                val idx0 = pos.toInt()
                val frac = (pos - idx0).toFloat()
                val sample = if (idx0 + 1 < n) {
                    filtered[idx0] + (filtered[idx0 + 1] - filtered[idx0]) * frac
                } else {
                    filtered[idx0]
                }
                if (outLen == buf.size) buf = buf.copyOf(buf.size * 2)
                buf[outLen++] = clampToShort(sample)
                pos += ratio
            }
            nextOutPos = pos - n.toDouble()
            prevSample = filtered[n - 1]
            hasPrev = true
            return buf.copyOf(outLen)
        }
    }

    fun importAudioUri(
        context: Context,
        uri: Uri,
        outputWavFile: File,
        fallbackTitle: String,
        cancelled: AtomicBoolean = AtomicBoolean(false),
        maxSamples: Long = MAX_IMPORT_SAMPLES,
    ): ImportResult {
        if (cancelled.get()) throw CancellationException("Import cancelled")
        val displayTitle = resolveDisplayTitle(context, uri, fallbackTitle)
        val parentDir = outputWavFile.parentFile
        parentDir?.mkdirs()

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var raf: RandomAccessFile? = null
        var totalOutSamples = 0L
        var truncated = false
        var success = false

        try {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw IOException("Could not open audio file")
            pfd.use { fd ->
                extractor.setDataSource(fd.fileDescriptor)
            }

            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || inputFormat == null) {
                throw IOException("No audio track found in selected file")
            }

            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IOException("Audio track missing MIME type")
            if (!inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE) ||
                !inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
            ) {
                throw IOException("Audio track missing sample rate or channel count")
            }
            var srcSampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcChannels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmEncoding = readPcmEncoding(inputFormat)
            if (srcSampleRate <= 0 || srcChannels <= 0) {
                throw IOException("Unsupported audio format ($srcSampleRate Hz, $srcChannels ch)")
            }

            // Free-space check before decoding (ADR 0022 / ADR 0064)
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(0L)
            } else {
                0L
            }
            val estimatedBytes = if (durationUs > 0L) {
                val cappedSamples = minOf(maxSamples, (durationUs * TARGET_SAMPLE_RATE) / 1_000_000L)
                maxOf(MIN_FREE_SPACE_BYTES, cappedSamples * 2L + 4L * 1024L * 1024L)
            } else {
                MIN_FREE_SPACE_BYTES
            }.coerceAtMost(MAX_ESTIMATED_WAV_BYTES)
            val usableSpace = parentDir?.usableSpace ?: 0L
            if (usableSpace > 0L && usableSpace < estimatedBytes) {
                throw IOException("Insufficient free storage space for audio import")
            }

            extractor.selectTrack(audioTrackIndex)
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            raf = RandomAccessFile(outputWavFile, "rw")
            raf.setLength(0L)
            raf.write(ByteArray(DictationAudioRecorder.HEADER_BYTES))

            var resampler = StreamingPcmResampler(srcSampleRate, TARGET_SAMPLE_RATE)
            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idleIterations = 0

            while (!outputDone) {
                if (cancelled.get()) {
                    throw CancellationException("Import cancelled")
                }

                var madeProgress = false
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(DECODE_TIMEOUT_US)
                    if (inIdx >= 0) {
                        madeProgress = true
                        val inBuf = decoder.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                decoder.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = decoder.dequeueOutputBuffer(bufferInfo, DECODE_TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        madeProgress = true
                        val outFmt = decoder.outputFormat
                        val newRate = if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        } else {
                            srcSampleRate
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            srcChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        pcmEncoding = readPcmEncoding(outFmt)
                        if (newRate > 0 && newRate != srcSampleRate) {
                            srcSampleRate = newRate
                            resampler = StreamingPcmResampler(srcSampleRate, TARGET_SAMPLE_RATE)
                        }
                    }
                    outIdx >= 0 -> {
                        madeProgress = true
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val pcmBytes = ByteArray(bufferInfo.size)
                            outBuf.get(pcmBytes)

                            val monoFloat = decodePcmToMonoFloat(pcmBytes, srcChannels, pcmEncoding)
                            val mono16k = resampler.process(monoFloat)
                            val remaining = (maxSamples - totalOutSamples).coerceAtLeast(0L)
                            val toWrite = minOf(mono16k.size.toLong(), remaining).toInt()
                            if (toWrite > 0) {
                                raf.write(shortsToLittleEndianBytes(mono16k, toWrite))
                                totalOutSamples += toWrite
                            }
                            if (toWrite < mono16k.size) {
                                truncated = true
                                outputDone = true
                            }
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }

                if (madeProgress) {
                    idleIterations = 0
                } else {
                    idleIterations++
                    if (idleIterations >= MAX_IDLE_ITERATIONS) {
                        if (inputDone && totalOutSamples > 0L) {
                            // Some OEM decoders stall instead of emitting EOS after input ends.
                            outputDone = true
                        } else {
                            throw IOException("Audio decoder timed out without progress")
                        }
                    }
                }
            }

            if (totalOutSamples <= 0L) {
                throw IOException("Decoded audio contains no samples")
            }

            raf.seek(0L)
            raf.write(DictationAudioRecorder.buildWavHeader(totalOutSamples * 2L))
            success = true

            val durationMs = (totalOutSamples * 1000L) / TARGET_SAMPLE_RATE
            return ImportResult(
                wavFile = outputWavFile,
                displayTitle = displayTitle,
                durationMs = durationMs,
                totalSamples = totalOutSamples,
                truncated = truncated,
            )
        } finally {
            try {
                codec?.stop()
            } catch (_: Throwable) {
            }
            try {
                codec?.release()
            } catch (_: Throwable) {
            }
            try {
                extractor.release()
            } catch (_: Throwable) {
            }
            try {
                raf?.close()
            } catch (_: Throwable) {
            }
            if (!success && outputWavFile.exists()) {
                try {
                    outputWavFile.delete()
                } catch (_: Throwable) {
                }
            }
        }
    }

    /**
     * Decodes raw PCM bytes in [pcmEncoding] (PCM16, PCM_FLOAT, or PCM_8BIT) and downmixes
     * [srcChannels] to mono float samples in PCM16 scale (`[-32768f, 32767f]`).
     */
    internal fun decodePcmToMonoFloat(
        pcmBytes: ByteArray,
        srcChannels: Int,
        pcmEncoding: Int = AudioFormat.ENCODING_PCM_16BIT,
    ): FloatArray {
        if (pcmBytes.isEmpty() || srcChannels <= 0) return FloatArray(0)
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_16BIT -> {
                val bytesPerFrame = srcChannels * 2
                val frameCount = pcmBytes.size / bytesPerFrame
                if (frameCount <= 0) return FloatArray(0)
                val bb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
                FloatArray(frameCount) {
                    var sum = 0f
                    for (c in 0 until srcChannels) sum += bb.short.toFloat()
                    sum / srcChannels.toFloat()
                }
            }
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val bytesPerFrame = srcChannels * 4
                val frameCount = pcmBytes.size / bytesPerFrame
                if (frameCount <= 0) return FloatArray(0)
                val bb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
                FloatArray(frameCount) {
                    var sum = 0f
                    for (c in 0 until srcChannels) {
                        val v = bb.float
                        sum += if (v.isFinite()) (v.coerceIn(-1f, 1f) * 32767f) else 0f
                    }
                    sum / srcChannels.toFloat()
                }
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val frameCount = pcmBytes.size / srcChannels
                if (frameCount <= 0) return FloatArray(0)
                var pos = 0
                FloatArray(frameCount) {
                    var sum = 0f
                    for (c in 0 until srcChannels) {
                        val unsigned = pcmBytes[pos++].toInt() and 0xFF
                        sum += (unsigned - 128) * 256f
                    }
                    sum / srcChannels.toFloat()
                }
            }
            else -> throw IOException("Unsupported PCM encoding ($pcmEncoding)")
        }
    }

    /** Convenience helper for single-buffer tests. */
    internal fun downmixAndResampleTo16kMono(
        pcm16Le: ByteArray,
        srcSampleRate: Int,
        srcChannels: Int,
        targetSampleRate: Int = TARGET_SAMPLE_RATE,
        pcmEncoding: Int = AudioFormat.ENCODING_PCM_16BIT,
    ): ShortArray {
        if (srcSampleRate <= 0 || srcChannels <= 0 || targetSampleRate <= 0) return ShortArray(0)
        val mono = decodePcmToMonoFloat(pcm16Le, srcChannels, pcmEncoding)
        if (mono.isEmpty()) return ShortArray(0)
        return StreamingPcmResampler(srcSampleRate, targetSampleRate).process(mono)
    }

    internal fun stripAudioExtension(fileName: String, fallback: String): String {
        val trimmed = fileName.trim()
        if (trimmed.isEmpty()) return fallback
        val dot = trimmed.lastIndexOf('.')
        val stem = if (dot > 0) trimmed.substring(0, dot).trim() else trimmed
        return stem.ifEmpty { fallback }.take(80)
    }

    private fun readPcmEncoding(format: MediaFormat): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            format.containsKey(MediaFormat.KEY_PCM_ENCODING)
        ) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        }
    }

    private fun resolveDisplayTitle(context: Context, uri: Uri, fallback: String): String {
        try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) {
                            return stripAudioExtension(name, fallback)
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }
        val last = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        return stripAudioExtension(last, fallback)
    }

    private fun clampToShort(value: Float): Short =
        value.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

    private fun shortsToLittleEndianBytes(samples: ShortArray, count: Int): ByteArray {
        val out = ByteArray(count * 2)
        for (i in 0 until count) {
            val v = samples[i].toInt()
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }
}
