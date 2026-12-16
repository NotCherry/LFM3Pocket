package com.notcherry.lfm3pocket

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * Default-assistant / ACTION_ASSIST entry. Routes the system assistant gesture
 * into Hanami's single chat entry and requests a voice session without
 * authorizing tools. Consent/confirmation stays in the existing tool flow.
 */
class AssistEntryActivity : Activity() {
    private var attachedInterfaceScale = InterfaceSize.DEFAULT
    private var attachedLanguageTag: String? = null

    override fun attachBaseContext(newBase: Context) {
        attachedInterfaceScale = InterfaceSize.read(newBase)
        attachedLanguageTag = AppLanguage.selectedTag(newBase)
        super.attachBaseContext(AppLanguage.wrap(InterfaceSize.wrap(newBase)))
    }

    override fun onResume() {
        super.onResume()
        InterfaceSize.recreateIfChanged(this, attachedInterfaceScale)
        AppLanguage.recreateIfChanged(this, attachedLanguageTag)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_FRESH_CHAT, true)
                .putExtra(MainActivity.EXTRA_ASSISTANT_VOICE_SESSION, true)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                ),
        )
        finish()
    }
}
