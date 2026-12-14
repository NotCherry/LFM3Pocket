package com.notcherry.lfm3pocket

/** User-selected speech input backend. Persisted as a stable wire name. */
enum class SpeechInputMode(
    @JvmField val wireName: String,
) {
    /** Existing LFM3-Omni audio-in path (default). */
    OMNI_AUDIO("omni_audio"),

    /** Optional Cactus Whistle on-device STT -> text pipeline. */
    CACTUS_WHISTLE_STT("cactus_whistle_stt"),

    /** Optional spelabs-ai/tstt C99 on-device STT -> text pipeline. */
    TSTT_STT("tstt_stt"),
    ;

    fun usesSttTextPipeline(): Boolean = this == CACTUS_WHISTLE_STT || this == TSTT_STT

    companion object {
        @JvmStatic
        fun fromWire(value: String?): SpeechInputMode {
            if (value == null) return OMNI_AUDIO
            for (mode in entries) {
                if (mode.wireName == value || mode.name.equals(value, ignoreCase = true)) return mode
            }
            return OMNI_AUDIO
        }
    }
}
