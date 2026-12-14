package com.notcherry.lfm3pocket

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Marker provider for the existing LFM3-Omni audio-in path (default). */
class OmniSpeechInputProvider : SttProvider {
    override fun mode(): SpeechInputMode = SpeechInputMode.OMNI_AUDIO

    override fun displayName(context: Context?): String =
        context?.getString(R.string.speech_input_omni) ?: "LFM3-Omni audio"

    override fun availability(context: Context?): SttAvailability = SttAvailability.ready()

    override fun transcribe(context: Context?, wavFile: File?, cancelled: AtomicBoolean?): SttResult =
        SttResult.unavailable("Use the LFM3-Omni audio path")
}
