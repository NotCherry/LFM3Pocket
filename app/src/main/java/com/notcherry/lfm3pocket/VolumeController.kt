package com.notcherry.lfm3pocket

import kotlin.math.roundToInt

/** Range and platform-policy checks for the four allowlisted Android volume streams. */
class VolumeController(audio: Audio?) {
    enum class Stream {
        MUSIC,
        ALARM,
        RING,
        NOTIFICATION,
    }

    interface Audio {
        fun isVolumeFixed(): Boolean
        fun minVolume(stream: Stream): Int
        fun maxVolume(stream: Stream): Int
        fun currentVolume(stream: Stream): Int
        fun setVolume(stream: Stream, index: Int)
    }

    private val audio: Audio = requireNotNull(audio) { "Missing audio dependency" }

    fun setVolume(streamName: String?, percent: Int): AndroidActionExecutor.ActionResult {
        val stream = stream(streamName)
        return when {
            stream == null ->
                result(false, "UNSUPPORTED_STREAM", "This audio stream is not allowlisted.")
            percent !in 0..MAX_PERCENT ->
                result(false, "INVALID_ARGUMENTS", "Volume percent must be in 0..100.")
            else -> applyVolume(stream, percent)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun applyVolume(stream: Stream, percent: Int): AndroidActionExecutor.ActionResult =
        try {
            if (audio.isVolumeFixed()) {
                result(false, "FIXED_VOLUME", "This device does not allow app-controlled volume changes.")
            } else {
                setStreamLevel(stream, percent)
            }
        } catch (_: SecurityException) {
            result(
                false,
                "POLICY_DENIED",
                "Android denied this volume change because it would change Do Not Disturb policy.",
            )
        } catch (_: RuntimeException) {
            unavailable()
        }

    private fun setStreamLevel(stream: Stream, percent: Int): AndroidActionExecutor.ActionResult {
        val min = audio.minVolume(stream)
        val max = audio.maxVolume(stream)
        if (min < 0 || max < min) return unavailable()
        val target = min + ((max - min) * (percent / PERCENT_DIVISOR)).roundToInt()
        audio.setVolume(stream, target)
        return if (audio.currentVolume(stream) != target) {
            result(false, "POLICY_RESTRICTED", "Android did not apply the requested volume level.")
        } else {
            result(true, "VOLUME_SET", "${label(stream)} volume set to $percent%.")
        }
    }

    companion object {
        private const val MAX_PERCENT = 100
        private const val PERCENT_DIVISOR = 100.0f

        private fun stream(name: String?): Stream? =
            when (name) {
                "music" -> Stream.MUSIC
                "alarm" -> Stream.ALARM
                "ring" -> Stream.RING
                "notification" -> Stream.NOTIFICATION
                else -> null
            }

        private fun label(stream: Stream): String =
            when (stream) {
                Stream.MUSIC -> "Music"
                Stream.ALARM -> "Alarm"
                Stream.RING -> "Ring"
                Stream.NOTIFICATION -> "Notification"
            }

        private fun unavailable(): AndroidActionExecutor.ActionResult =
            result(false, "AUDIO_UNAVAILABLE", "Android audio volume is unavailable right now.")

        private fun result(
            success: Boolean,
            status: String,
            message: String,
        ): AndroidActionExecutor.ActionResult = AndroidActionExecutor.ActionResult(success, status, message)
    }
}
