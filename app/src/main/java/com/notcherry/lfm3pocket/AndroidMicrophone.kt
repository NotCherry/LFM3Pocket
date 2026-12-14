package com.notcherry.lfm3pocket

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.IOException

/** Thread-confined AudioRecord adapter; non-blocking reads make cancellation independent of audio delivery. */
class AndroidMicrophone @Throws(IOException::class) constructor() : RecordingController.Source {
    private val recorder: AudioRecord

    init {
        val minimum = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minimum <= 0) {
            throw IOException("This device cannot record 16 kHz microphone audio")
        }
        recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minimum, MIN_BUFFER_BYTES),
            )
        } catch (denied: SecurityException) {
            throw IOException("Microphone permission required", denied)
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IOException("Microphone initialization failed")
        }
    }

    @Throws(IOException::class)
    override fun start() {
        recorder.startRecording()
        if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            throw IOException("Microphone did not start")
        }
    }

    override fun read(samples: ShortArray): Int =
        recorder.read(samples, 0, samples.size, AudioRecord.READ_NON_BLOCKING)

    override fun close() {
        try {
            recorder.stop()
        } catch (_: IllegalStateException) {
            // AudioRecord was never started or already stopped.
        } finally {
            recorder.release()
        }
    }

    companion object {
        private const val SAMPLE_RATE_HZ = 16_000
        private const val MIN_BUFFER_BYTES = 8_192
    }
}
