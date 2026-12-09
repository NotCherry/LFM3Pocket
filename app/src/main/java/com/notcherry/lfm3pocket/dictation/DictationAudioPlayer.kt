package com.notcherry.lfm3pocket.dictation

import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Build
import java.io.File

/**
 * Lightweight local WAV player supporting play/pause, scrubbing, and playback speed
 * (1.0x / 1.5x / 2.0x) for bidirectional waveform and transcript navigation.
 */
class DictationAudioPlayer : AutoCloseable {
    private var player: MediaPlayer? = null
    private var loadedPath: String = ""
    @Volatile
    private var playbackSpeed: Float = 1.0f

    fun load(wavFile: File): Boolean {
        if (!wavFile.isFile || wavFile.length() <= 44L) return false
        if (loadedPath == wavFile.absolutePath && player != null) return true
        releasePlayer()
        return try {
            val mp = MediaPlayer()
            mp.setDataSource(wavFile.absolutePath)
            mp.prepare()
            player = mp
            loadedPath = wavFile.absolutePath
            applySpeed(playbackSpeed)
            true
        } catch (_: Throwable) {
            releasePlayer()
            false
        }
    }

    fun isPlaying(): Boolean = try {
        player?.isPlaying == true
    } catch (_: Throwable) {
        false
    }

    fun play() {
        try {
            player?.start()
        } catch (_: Throwable) {
        }
    }

    fun pause() {
        try {
            if (player?.isPlaying == true) player?.pause()
        } catch (_: Throwable) {
        }
    }

    fun seekTo(ms: Long) {
        try {
            val mp = player ?: return
            val clamped = ms.coerceIn(0L, mp.duration.toLong().coerceAtLeast(0L)).toInt()
            mp.seekTo(clamped)
        } catch (_: Throwable) {
        }
    }

    fun currentPositionMs(): Long = try {
        player?.currentPosition?.toLong()?.coerceAtLeast(0L) ?: 0L
    } catch (_: Throwable) {
        0L
    }

    fun setSpeed(speed: Float) {
        playbackSpeed = speed.coerceIn(0.5f, 2.5f)
        applySpeed(playbackSpeed)
    }

    private fun applySpeed(speed: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val mp = player ?: return
        try {
            val wasPlaying = mp.isPlaying
            val params: PlaybackParams = mp.playbackParams
            params.speed = speed
            mp.playbackParams = params
            if (!wasPlaying && mp.isPlaying) {
                mp.pause()
            }
        } catch (_: Throwable) {
        }
    }

    private fun releasePlayer() {
        val mp = player
        player = null
        loadedPath = ""
        try {
            mp?.release()
        } catch (_: Throwable) {
        }
    }

    override fun close() {
        releasePlayer()
    }
}
