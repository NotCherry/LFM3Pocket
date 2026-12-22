package com.notcherry.lfm3pocket.dictation

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * 16 kHz mono PCM16 audio recorder writing an append-only, crash-safe WAV file
 * anchored to a monotonic sample counter. Runs on its own audio capture thread
 * and never touches `ModelRuntime.worker()` (`hanami-infer`).
 */
class DictationAudioRecorder {
    companion object {
        const val SAMPLE_RATE = 16_000
        private const val CHANNELS = 1
        private const val BITS_PER_SAMPLE = 16
        const val HEADER_BYTES = 44
        private const val WRITE_BUFFER_BYTES = 16_384
        private const val CHECKPOINT_INTERVAL_SAMPLES = SAMPLE_RATE * 10

        internal fun buildWavHeader(pcmBytes: Long): ByteArray {
            val safePcm = pcmBytes.coerceAtLeast(0L)
            val header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            val byteRate = SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8)
            val blockAlign = (CHANNELS * (BITS_PER_SAMPLE / 8)).toShort()
            header.put("RIFF".toByteArray(Charsets.US_ASCII))
            header.putInt((36L + safePcm).toInt())
            header.put("WAVE".toByteArray(Charsets.US_ASCII))
            header.put("fmt ".toByteArray(Charsets.US_ASCII))
            header.putInt(16)
            header.putShort(1) // PCM
            header.putShort(CHANNELS.toShort())
            header.putInt(SAMPLE_RATE)
            header.putInt(byteRate)
            header.putShort(blockAlign)
            header.putShort(BITS_PER_SAMPLE.toShort())
            header.put("data".toByteArray(Charsets.US_ASCII))
            header.putInt(safePcm.toInt())
            return header.array()
        }
    }

    data class RecordingResult(
        val wavFile: File,
        val durationMs: Long,
        val totalSamples: Long,
    )

    private val recording = AtomicBoolean(false)
    @Volatile
    private var captureThread: Thread? = null
    @Volatile
    private var lastResult: RecordingResult? = null
    @Volatile
    private var completedCleanly: Boolean = false

    fun isRecording(): Boolean = recording.get()

    @SuppressLint("MissingPermission")
    fun start(
        outputFile: File,
        onLevel: (rmsNormalized: Float, elapsedMs: Long, speechActive: Boolean) -> Unit,
        onError: (String) -> Unit,
        onPcmFrame: ((ShortArray, Int) -> Unit)? = null,
    ): Boolean {
        if (!recording.compareAndSet(false, true)) return false
        lastResult = null
        completedCleanly = false
        outputFile.parentFile?.mkdirs()

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            recording.set(false)
            onError("AudioRecord unsupported ($minBuf)")
            return false
        }

        val bufferSize = maxOf(minBuf * 2, SAMPLE_RATE / 4 * 2)
        val audioRecord = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            )
        } catch (t: Throwable) {
            recording.set(false)
            onError(t.message ?: "AudioRecord init failed")
            return false
        }

        if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            audioRecord.release()
            recording.set(false)
            onError("AudioRecord not initialized")
            return false
        }

        val thread = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
            var raf: RandomAccessFile? = null
            var totalSamples = 0L
            var hadError = false
            try {
                raf = RandomAccessFile(outputFile, "rw")
                raf.setLength(0L)
                raf.write(ByteArray(HEADER_BYTES))
                audioRecord.startRecording()
                if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    hadError = true
                    onError("AudioRecord failed to enter recording state")
                    return@Thread
                }

                val shortBuf = ShortArray(512) // 32 ms frame @ 16 kHz (matches Silero VAD v5)
                val byteBuf = ByteArray(shortBuf.size * 2)
                val writeBuf = ByteArray(WRITE_BUFFER_BYTES)
                var writeBufPos = 0
                var samplesSinceFlush = 0L

                while (recording.get()) {
                    val read = audioRecord.read(shortBuf, 0, shortBuf.size)
                    if (read < 0) {
                        hadError = true
                        onError("AudioRecord read error ($read)")
                        break
                    }
                    if (read == 0) continue
                    if (onPcmFrame != null) {
                        try {
                            onPcmFrame(shortBuf, read)
                        } catch (_: Throwable) {
                            // Never let a live-caption consumer interrupt lossless WAV capture.
                        }
                    }

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val s = shortBuf[i].toInt()
                        sumSq += (s * s).toDouble()
                        byteBuf[i * 2] = (s and 0xFF).toByte()
                        byteBuf[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                    }
                    val bytesToWrite = read * 2
                    if (writeBufPos + bytesToWrite > writeBuf.size) {
                        raf.write(writeBuf, 0, writeBufPos)
                        writeBufPos = 0
                    }
                    if (bytesToWrite <= writeBuf.size) {
                        System.arraycopy(byteBuf, 0, writeBuf, writeBufPos, bytesToWrite)
                        writeBufPos += bytesToWrite
                    } else {
                        raf.write(byteBuf, 0, bytesToWrite)
                    }
                    totalSamples += read
                    samplesSinceFlush += read

                    if (samplesSinceFlush >= CHECKPOINT_INTERVAL_SAMPLES) {
                        if (writeBufPos > 0) {
                            raf.write(writeBuf, 0, writeBufPos)
                            writeBufPos = 0
                        }
                        patchWavHeader(raf, totalSamples * 2L)
                        samplesSinceFlush = 0L
                    }

                    val rms = sqrt(sumSq / read).toFloat() / 32768f
                    val normalized = (rms * 5.5f).coerceIn(0.05f, 1.0f)
                    val elapsedMs = (totalSamples * 1000L) / SAMPLE_RATE
                    onLevel(normalized, elapsedMs, rms >= 0.015f)
                }
                if (writeBufPos > 0) {
                    raf.write(writeBuf, 0, writeBufPos)
                    writeBufPos = 0
                }
                patchWavHeader(raf, totalSamples * 2L)
                if (!hadError && totalSamples > 0L) {
                    lastResult = RecordingResult(
                        wavFile = outputFile,
                        durationMs = (totalSamples * 1000L) / SAMPLE_RATE,
                        totalSamples = totalSamples,
                    )
                    completedCleanly = true
                }
            } catch (t: Throwable) {
                hadError = true
                onError(t.message ?: "Recording failed")
            } finally {
                try {
                    if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        audioRecord.stop()
                    }
                } catch (_: Throwable) {
                }
                try {
                    audioRecord.release()
                } catch (_: Throwable) {
                }
                try {
                    raf?.close()
                } catch (_: Throwable) {
                }
                recording.set(false)
            }
        }, "hanami-dictation-rec")

        captureThread = thread
        thread.start()
        return true
    }

    /**
     * Signals recording to stop and waits for the capture thread to flush the WAV header.
     * Must be invoked from a background thread (never the UI thread).
     * Returns `null` if recording failed, produced zero samples, or timed out waiting to join.
     */
    fun stop(): RecordingResult? {
        recording.set(false)
        val t = captureThread
        captureThread = null
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.join(2_000L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
            if (t.isAlive) {
                return null
            }
        }
        return if (completedCleanly) lastResult else null
    }

    private fun patchWavHeader(raf: RandomAccessFile, pcmBytes: Long) {
        val pos = raf.filePointer
        raf.seek(0L)
        raf.write(buildWavHeader(pcmBytes))
        raf.seek(pos)
    }
}
