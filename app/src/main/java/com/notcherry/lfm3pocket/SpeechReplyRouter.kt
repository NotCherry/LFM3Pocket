package com.notcherry.lfm3pocket

/**
 * Small integration seam for optional English tiny-voca TTS (#voice epic / PR #149).
 * Omni generation stays the default when the setting is off.
 */
class SpeechReplyRouter(
    private val preferences: RuntimePreferences,
    private val packStore: TinyVocaPackStore,
) {
    fun select(spokenText: String?): SpeechReplyBackend {
        val enabled = preferences.tinyVocaEnglishTtsEnabled()
        val packReady = packStore.isReady()
        val phonemizerReady = enabled && packReady &&
            TinyVocaPhonemizerBridge.ensureLoaded(packStore.phonemizerDir())
        return route(enabled, packReady, phonemizerReady, spokenText)
    }

    companion object {
        /** Unit-test seam without Android preferences or storage. */
        @JvmStatic
        fun route(
            tinyVocaEnabled: Boolean,
            packReady: Boolean,
            phonemizerReady: Boolean,
            spokenText: String?,
        ): SpeechReplyBackend =
            when {
                !tinyVocaEnabled -> SpeechReplyBackend.OMNI
                EnglishSpeechHeuristics.classify(spokenText) != EnglishSpeechHeuristics.LikelyLanguage.ENGLISH ->
                    SpeechReplyBackend.OMNI
                packReady && phonemizerReady -> SpeechReplyBackend.TINY_VOCA
                else -> SpeechReplyBackend.SYSTEM_TTS
            }
    }
}
