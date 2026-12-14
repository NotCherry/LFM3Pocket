package com.notcherry.lfm3pocket

/** Bounds and voice selection for local Omni speech generation. */
class SpeechOptions(
    language: String?,
    voice: String?,
    @JvmField val maxFrames: Int,
) {
    @JvmField
    val language: String

    @JvmField
    val voice: String

    init {
        if (language == null || language.trim { it <= ' ' }.isEmpty()) throw IllegalArgumentException("language")
        if (voice == null || voice.trim { it <= ' ' }.isEmpty()) throw IllegalArgumentException("voice")
        if (maxFrames < 1 || maxFrames > MAX_FRAMES_LIMIT) {
            throw IllegalArgumentException("maxFrames")
        }
        this.language = language.trim { it <= ' ' }
        this.voice = voice.trim { it <= ' ' }
    }

    companion object {
        const val MAX_FRAMES_LIMIT: Int = 4096

        @JvmField
        val DEFAULT: SpeechOptions = SpeechOptions("en", "female", 1024)

        /**
         * Speech frames are not chat tokens. Budget scales with spoken text length so long
         * replies are less likely to cut off mid-sentence (hard cap [MAX_FRAMES_LIMIT]).
         */
        @JvmStatic
        fun framesForText(text: String?): Int {
            val chars = text?.trim { it <= ' ' }?.length ?: 0
            val frames = 1024 + maxOf(0, chars) * 2
            return maxOf(512, minOf(MAX_FRAMES_LIMIT, frames))
        }
    }
}
