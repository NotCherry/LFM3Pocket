package com.notcherry.lfm3pocket

import android.content.Intent
import android.os.RemoteException
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Placeholder recognition service required by VoiceInteractionService metadata.
 * Hanami does not perform system speech recognition yet.
 */
class HanamiRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback) {
        try {
            listener.error(SpeechRecognizer.ERROR_CLIENT)
        } catch (_: RemoteException) {
            // Best-effort callback error reporting.
        }
    }

    override fun onCancel(listener: Callback) {
        // Placeholder recognition service.
    }

    override fun onStopListening(listener: Callback) {
        // Placeholder recognition service.
    }
}
