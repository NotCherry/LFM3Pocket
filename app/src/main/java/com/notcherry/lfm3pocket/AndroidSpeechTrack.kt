package com.notcherry.lfm3pocket

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/** Production AudioTrack adapter for local spoken-response playback. */
class AndroidSpeechTrack : PlaybackController.Track {
    @Volatile
    private var track: AudioTrack? = null

    @Volatile
    private var aborted: Boolean = false
    private var sampleRateHz: Int = 0
    private var totalFramesWritten: Long = 0L

    override fun start(sampleRateHz: Int, channels: Int, bitsPerSample: Int) {
        require(channels == 1 && bitsPerSample == 16) { "Only mono PCM16 playback is supported" }
        val min = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        check(min > 0) { "AudioTrack buffer unavailable" }
        aborted = false
        this.sampleRateHz = sampleRateHz
        this.totalFramesWritten = 0L
        val built = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRateHz)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(min, sampleRateHz))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = built
        built.play()
    }

    override fun write(pcm: ByteArray) {
        val current = checkNotNull(track) { "Track is not started" }
        var written = 0
        while (written < pcm.size && !aborted) {
            val n = current.write(pcm, written, pcm.size - written)
            if (n < 0) {
                if (aborted) return
                error("AudioTrack write failed: $n")
            }
            if (n == 0) break
            written += n
            totalFramesWritten += n / 2L
        }
    }

    @Throws(InterruptedException::class)
    override fun drain() {
        val current = track
        if (current == null || aborted || totalFramesWritten <= 0L) return
        try {
            // In MODE_STREAM, stop() without pause()/flush() drains buffered audio cleanly.
            current.stop()
        } catch (_: IllegalStateException) {
            return
        }
        awaitPlaybackDrain(current)
    }

    @Throws(InterruptedException::class)
    private fun awaitPlaybackDrain(current: AudioTrack) {
        val expectedMs = maxOf(400L, (totalFramesWritten * 1000L) / maxOf(8000, sampleRateHz) + 800L)
        val deadline = System.currentTimeMillis() + minOf(expectedMs, 5_000L)
        var lastPos = -1L
        var stalledSince = 0L
        var waiting = true
        while (waiting && !aborted && System.currentTimeMillis() < deadline) {
            val headPos = readUnsignedHeadPosition(current)
            val now = System.currentTimeMillis()
            when {
                headPos == null || headPos >= totalFramesWritten || (lastPos > 0L && headPos < lastPos) -> {
                    waiting = false
                }
                headPos == lastPos && stalledSince == 0L -> stalledSince = now
                headPos == lastPos && now - stalledSince >= stallLimitMs(headPos) -> waiting = false
                headPos != lastPos -> {
                    lastPos = headPos
                    stalledSince = 0L
                }
            }
            if (waiting) Thread.sleep(15L)
        }
    }

    private fun stallLimitMs(headPos: Long): Long = if (headPos == 0L) 600L else 300L

    private fun readUnsignedHeadPosition(current: AudioTrack): Long? =
        try {
            current.playbackHeadPosition.toLong() and 0xffffffffL
        } catch (_: IllegalStateException) {
            null
        }

    override fun stop() {
        aborted = true
        val current = track ?: return
        try {
            current.pause()
        } catch (_: IllegalStateException) {
            // Best-effort teardown.
        }
        try {
            current.flush()
        } catch (_: IllegalStateException) {
            // Best-effort teardown.
        }
        try {
            current.stop()
        } catch (_: IllegalStateException) {
            // Best-effort teardown.
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override fun close() {
        val current = track
        track = null
        if (current == null) return
        try {
            current.release()
        } catch (_: RuntimeException) {
            // Best-effort release.
        }
    }
}
