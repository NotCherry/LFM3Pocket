package com.notcherry.lfm3pocket

import android.content.Intent
import android.service.voice.VoiceInteractionService

/** Enables the system assistant gesture to route into Hanami's assist entry. */
class HanamiVoiceInteractionService : VoiceInteractionService() {
    override fun onLaunchVoiceAssistFromKeyguard() {
        startActivity(
            Intent(this, AssistEntryActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
