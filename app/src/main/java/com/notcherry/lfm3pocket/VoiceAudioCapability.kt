package com.notcherry.lfm3pocket

import android.content.Context

/** Whether voice actions can accept microphone input with the active model/provider. */
object VoiceAudioCapability {
    @JvmStatic
    fun voiceActionsEnabled(engine: InferenceEngine?, modelHandle: Long): Boolean =
        modelHandle != 0L && engine != null && engine.supportsVoiceAudioIn(modelHandle)

    @JvmStatic
    fun voiceActionsEnabled(context: Context?, engine: InferenceEngine?, modelHandle: Long): Boolean =
        when {
            modelHandle == 0L -> false
            RuntimePreferences(context).speechInputMode().usesSttTextPipeline() ->
                SpeechInputProviders.current(context).availability(context).available
            else -> voiceActionsEnabled(engine, modelHandle)
        }

    @JvmStatic
    fun disabledReason(context: Context, engine: InferenceEngine?, modelHandle: Long): String {
        if (modelHandle == 0L) return context.getString(R.string.loading_model)
        val prefs = RuntimePreferences(context)
        return if (prefs.speechInputMode().usesSttTextPipeline()) {
            sttDisabledReason(context, prefs.speechInputMode())
        } else if (engine == null || !engine.supportsVoiceAudioIn(modelHandle)) {
            context.getString(R.string.voice_no_audio_model)
        } else {
            ""
        }
    }

    private fun sttDisabledReason(context: Context, mode: SpeechInputMode): String {
        val availability = SpeechInputProviders.current(context).availability(context)
        if (availability.available) return ""
        val missingRes = if (mode == SpeechInputMode.TSTT_STT) {
            R.string.speech_input_tstt_status_missing
        } else {
            R.string.speech_input_cactus_status_missing
        }
        val unavailRes = if (mode == SpeechInputMode.TSTT_STT) {
            R.string.speech_input_tstt_unavailable
        } else {
            R.string.speech_input_cactus_unavailable
        }
        val detail = if (availability.message.isNullOrEmpty()) {
            context.getString(missingRes)
        } else {
            availability.message
        }
        return context.getString(unavailRes, detail)
    }
}
