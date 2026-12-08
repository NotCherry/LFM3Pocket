package com.notcherry.lfm3pocket;

import android.content.Context;

/** Whether voice actions can accept microphone input with the active model/provider. */
public final class VoiceAudioCapability {
    private VoiceAudioCapability() {}

    public static boolean voiceActionsEnabled(InferenceEngine engine, long modelHandle) {
        return modelHandle != 0L && engine != null && engine.supportsVoiceAudioIn(modelHandle);
    }

    public static boolean voiceActionsEnabled(Context context, InferenceEngine engine, long modelHandle) {
        if (modelHandle == 0L) return false;
        RuntimePreferences prefs = new RuntimePreferences(context);
        if (prefs.speechInputMode().usesSttTextPipeline()) {
            return SpeechInputProviders.current(context).availability(context).available;
        }
        return voiceActionsEnabled(engine, modelHandle);
    }

    public static String disabledReason(Context context, InferenceEngine engine, long modelHandle) {
        if (modelHandle == 0L) return context.getString(R.string.loading_model);
        RuntimePreferences prefs = new RuntimePreferences(context);
        if (prefs.speechInputMode().usesSttTextPipeline()) {
            SpeechInputMode mode = prefs.speechInputMode();
            SttAvailability availability = SpeechInputProviders.current(context).availability(context);
            if (!availability.available) {
                int missingRes = mode == SpeechInputMode.TSTT_STT
                        ? R.string.speech_input_tstt_status_missing
                        : R.string.speech_input_cactus_status_missing;
                int unavailRes = mode == SpeechInputMode.TSTT_STT
                        ? R.string.speech_input_tstt_unavailable
                        : R.string.speech_input_cactus_unavailable;
                String detail = availability.message == null || availability.message.isEmpty()
                        ? context.getString(missingRes)
                        : availability.message;
                return context.getString(unavailRes, detail);
            }
            return "";
        }
        if (engine == null || !engine.supportsVoiceAudioIn(modelHandle)) {
            return context.getString(R.string.voice_no_audio_model);
        }
        return "";
    }
}