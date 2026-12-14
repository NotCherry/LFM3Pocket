package com.notcherry.lfm3pocket

/** Voice-action capture limits (tighter than generic chat recording). */
object VoiceListenLimits {
    const val SAMPLE_RATE_HZ: Int = 16_000

    /** Shade Talk automatic stop (~8 s). */
    const val TALK_TIMEOUT_MS: Int = 8_000

    /** PTT and confirm clips cap (~30 s at 16 kHz). */
    const val MAX_ACTION_SECONDS: Int = 30
    const val MAX_ACTION_SAMPLES: Int = SAMPLE_RATE_HZ * MAX_ACTION_SECONDS

    /** Confirm listen window (~2 s target cap). */
    const val MAX_CONFIRM_SECONDS: Int = 3
}
