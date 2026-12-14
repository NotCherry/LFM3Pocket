package com.notcherry.lfm3pocket

import android.content.Context

/** Resolves the active speech input provider from persisted settings. */
object SpeechInputProviders {
    @JvmStatic
    fun forMode(mode: SpeechInputMode?): SttProvider =
        when (mode) {
            SpeechInputMode.CACTUS_WHISTLE_STT -> CactusWhistleSttProvider()
            SpeechInputMode.TSTT_STT -> TsttSttProvider()
            else -> OmniSpeechInputProvider()
        }

    @JvmStatic
    fun current(context: Context?): SttProvider {
        val prefs = RuntimePreferences(context)
        return forMode(prefs.speechInputMode())
    }

    @JvmStatic
    fun usesSttTextPipeline(context: Context?): Boolean =
        RuntimePreferences(context).speechInputMode().usesSttTextPipeline()
}
