package com.notcherry.lfm3pocket.dictation

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Build
import java.io.File

/**
 * Lightweight local WAV player supporting play/pause, scrubbing, and playback speed
 * (1.0x / 1.5x / 2.0x) for bidirectional waveform and transcript navigation.
 */
class DictationAudioPlayer(context: Context? = null) : AutoCloseable {
    private val audioManager: AudioManager? =
        context?.applicationContext?.getSystemService(AudioManager::class.java)
    private var focusRequest: AudioFocusRequest? = null
    private var player: MediaPlayer? = null
    private var loadedPath: String = ""
    @Volatile
    private var playbackSpeed: Float = 1.0f

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
        ) {
            pause()
        }
    }

    fun load(wavFile: File): Boolean {
        if (!wavFile.isFile || wavFile.length() <= 44L) return false
        if (loadedPath == wavFile.absolutePath && player != null) return true
        close()
        return try {
            val mp = MediaPlayer()
            mp.setDataSource(wavFile.absolutePath)
            mp.setOnCompletionListener { abandonAudioFocus() }
            mp.prepare()
            player = mp
            loadedPath = wavFile.absolutePath
            applySpeed(playbackSpeed)
            true
        } catch (_: Throwable) {
            close()
            false
        }
    }

    fun isPlaying(): Boolean = try {
        player?.isPlaying == true
    } catch (_: Throwable) {
        false
    }

    fun play() {
        val mp = player ?: return
        val manager = audioManager
        if (manager != null) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
                .also { focusRequest = it }
            if (manager.requestAudioFocus(req) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        }
        try {
            mp.start()
        } catch (_: Throwable) {
            abandonAudioFocus()
        }
    }

    fun pause() {
        try {
            if (player?.isPlaying == true) player?.pause()
        } catch (_: Throwable) {
        } finally {
            abandonAudioFocus()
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

    private fun abandonAudioFocus() {
        val req = focusRequest ?: return
        try {
            audioManager?.abandonAudioFocusRequest(req)
        } catch (_: Throwable) {
        }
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

    override fun close() {
        abandonAudioFocus()
        val mp = player
        player = null
        loadedPath = ""
        try {
            mp?.release()
        } catch (_: Throwable) {
        }
    }
}
