package com.notcherry.lfm3pocket.dictation

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Decodes external audio files (WAV, M4A, MP3, OGG, AAC, FLAC) selected via SAF
 * using Android's built-in [MediaExtractor] and [MediaCodec], downmixing multi-channel
 * PCM and linearly resampling to canonical 16 kHz mono PCM16 WAV.
 *
 * Enforces a hard duration cap ([MAX_IMPORT_SAMPLES] = 2 hours) and deletes partial
 * output files on error so malformed or huge files cannot exhaust storage or RAM.
 */
object DictationAudioImporter {
    const val TARGET_SAMPLE_RATE = DictationAudioRecorder.SAMPLE_RATE
    const val MAX_IMPORT_DURATION_SEC = 7_200L // 2 hours
    const val MAX_IMPORT_SAMPLES = TARGET_SAMPLE_RATE.toLong() * MAX_IMPORT_DURATION_SEC
    private const val DECODE_TIMEOUT_US = 10_000L

    data class ImportResult(
        val wavFile: File,
        val displayTitle: String,
        val durationMs: Long,
        val totalSamples: Long,
        val truncated: Boolean,
    )

    fun importAudioUri(
        context: Context,
        uri: Uri,
        outputWavFile: File,
        fallbackTitle: String,
        maxSamples: Long = MAX_IMPORT_SAMPLES,
    ): ImportResult {
        val displayTitle = resolveDisplayTitle(context, uri, fallbackTitle)
        outputWavFile.parentFile?.mkdirs()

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
            if (srcSampleRate <= 0 || srcChannels <= 0) {
                throw IOException("Unsupported audio format ($srcSampleRate Hz, $srcChannels ch)")
            }

            extractor.selectTrack(audioTrackIndex)
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            raf = RandomAccessFile(outputWavFile, "rw")
            raf.setLength(0L)
            raf.write(ByteArray(DictationAudioRecorder.HEADER_BYTES))

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(DECODE_TIMEOUT_US)
                    if (inIdx >= 0) {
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
                        val outFmt = decoder.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            srcSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            srcChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val pcmBytes = ByteArray(bufferInfo.size)
                            outBuf.get(pcmBytes)

                            val mono16k = downmixAndResampleTo16kMono(
                                pcm16Le = pcmBytes,
                                srcSampleRate = srcSampleRate,
                                srcChannels = srcChannels,
                            )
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
     * Pure-Kotlin PCM16 little-endian multi-channel downmixer and linear resampler to 16 kHz mono.
     */
    internal fun downmixAndResampleTo16kMono(
        pcm16Le: ByteArray,
        srcSampleRate: Int,
        srcChannels: Int,
        targetSampleRate: Int = TARGET_SAMPLE_RATE,
    ): ShortArray {
        if (pcm16Le.size < 2 || srcSampleRate <= 0 || srcChannels <= 0 || targetSampleRate <= 0) {
            return ShortArray(0)
        }
        val bytesPerFrame = srcChannels * 2
        val frameCount = pcm16Le.size / bytesPerFrame
        if (frameCount <= 0) return ShortArray(0)

        val mono = FloatArray(frameCount)
        val bb = ByteBuffer.wrap(pcm16Le).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until frameCount) {
            var sum = 0f
            for (c in 0 until srcChannels) {
                sum += bb.short.toFloat()
            }
            mono[f] = sum / srcChannels.toFloat()
        }

        if (srcSampleRate == targetSampleRate) {
            return ShortArray(frameCount) { i -> clampToShort(mono[i]) }
        }

        val ratio = srcSampleRate.toDouble() / targetSampleRate.toDouble()
        val outCount = maxOf(1, (frameCount / ratio).toInt())
        val out = ShortArray(outCount)
        for (i in 0 until outCount) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, frameCount - 1)
            val idx1 = (idx0 + 1).coerceAtMost(frameCount - 1)
            val frac = (srcPos - idx0).toFloat()
            val sample = mono[idx0] + (mono[idx1] - mono[idx0]) * frac
            out[i] = clampToShort(sample)
        }
        return out
    }

    internal fun stripAudioExtension(fileName: String, fallback: String): String {
        val trimmed = fileName.trim()
        if (trimmed.isEmpty()) return fallback
        val dot = trimmed.lastIndexOf('.')
        val stem = if (dot > 0) trimmed.substring(0, dot).trim() else trimmed
        return stem.ifEmpty { fallback }.take(80)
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
