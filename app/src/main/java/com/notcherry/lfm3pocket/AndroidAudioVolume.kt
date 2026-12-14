package com.notcherry.lfm3pocket

import android.content.Context
import android.media.AudioManager
import android.os.Build

/** AudioManager adapter that changes only the validated legacy stream and uses no UI/playback flags. */
class AndroidAudioVolume(context: Context?) : VolumeController.Audio {
    private val manager: AudioManager?

    init {
        var found: AudioManager? = null
        @Suppress("TooGenericExceptionCaught")
        try {
            found = context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        } catch (_: RuntimeException) {
            // An unattached Application is used by a default-deny contract test.
        }
        manager = found
    }

    override fun isVolumeFixed(): Boolean = requireManager().isVolumeFixed

    override fun minVolume(stream: VolumeController.Stream): Int {
        val audio = requireManager()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            audio.getStreamMinVolume(streamType(stream))
        } else {
            0
        }
    }

    override fun maxVolume(stream: VolumeController.Stream): Int =
        requireManager().getStreamMaxVolume(streamType(stream))

    override fun currentVolume(stream: VolumeController.Stream): Int =
        requireManager().getStreamVolume(streamType(stream))

    override fun setVolume(stream: VolumeController.Stream, index: Int) {
        requireManager().setStreamVolume(streamType(stream), index, 0)
    }

    private fun requireManager(): AudioManager =
        checkNotNull(manager) { "Audio service is unavailable" }

    companion object {
        private fun streamType(stream: VolumeController.Stream): Int =
            when (stream) {
                VolumeController.Stream.MUSIC -> AudioManager.STREAM_MUSIC
                VolumeController.Stream.ALARM -> AudioManager.STREAM_ALARM
                VolumeController.Stream.RING -> AudioManager.STREAM_RING
                VolumeController.Stream.NOTIFICATION -> AudioManager.STREAM_NOTIFICATION
            }
    }
}
