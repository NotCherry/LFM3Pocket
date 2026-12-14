package com.notcherry.lfm3pocket

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/** Requests transient media audio focus for local spoken-response playback. */
class AndroidPlaybackFocus(context: Context) {
    private val manager: AudioManager? =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var request: AudioFocusRequest? = null
    private val listener = AudioManager.OnAudioFocusChangeListener {
        // PlaybackController.stop() is driven by the UI Stop control.
    }

    @Suppress("DEPRECATION")
    fun request(): Boolean {
        val audioManager = manager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setOnAudioFocusChangeListener(listener)
                .build()
            request = focusRequest
            audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            audioManager.requestAudioFocus(
                listener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    @Suppress("DEPRECATION")
    fun abandon() {
        val audioManager = manager ?: return
        val activeRequest = request
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && activeRequest != null) {
            audioManager.abandonAudioFocusRequest(activeRequest)
            request = null
        } else {
            audioManager.abandonAudioFocus(listener)
        }
    }
}
