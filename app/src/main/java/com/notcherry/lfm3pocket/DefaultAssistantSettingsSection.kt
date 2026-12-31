package com.notcherry.lfm3pocket

import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import java.util.function.Consumer

/** Settings scroll row for choosing the device default assistant. */
@Suppress("TooGenericExceptionCaught", "SwallowedException", "UnusedParameter")
class DefaultAssistantSettingsSection(
    private val ui: SettingsUiFactory,
    private val deps: Deps,
) {
    class Deps(
        @JvmField val launchActivity: Consumer<Intent>,
        @JvmField val launchActivityForResult: Consumer<Intent>,
        @JvmField val chatStatus: Consumer<CharSequence>,
    ) {
        constructor(
            launchActivity: Consumer<Intent>,
            chatStatus: Consumer<CharSequence>,
        ) : this(launchActivity, launchActivity, chatStatus)
    }

    fun mount(configuration: LinearLayout, inkMuted: Int) {
        val card = StillwaterSettingsLedger.flatSection(
            configuration,
            ui.getString(R.string.default_assistant_heading),
        )
        StillwaterUi.settingsHelp(card, ui.getString(R.string.default_assistant_help))
        val defaultAssistantButton = ui.button(ui.getString(R.string.default_assistant_button))
        defaultAssistantButton.id = R.id.settings_default_assistant
        StillwaterUi.outlined(defaultAssistantButton)
        defaultAssistantButton.setOnClickListener { openDefaultAssistantPicker() }
        StillwaterReadable.addFlexibleFullWidth(card, defaultAssistantButton, 48)
    }

    private fun openDefaultAssistantPicker() {
        val activity = ui.settingsActivity()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val roles = activity.getSystemService(RoleManager::class.java)
                if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
                    deps.launchActivityForResult.accept(
                        roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT),
                    )
                    return
                }
            }
            deps.launchActivity.accept(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
        } catch (e: Exception) {
            try {
                deps.launchActivity.accept(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            } catch (nested: Exception) {
                deps.chatStatus.accept(ui.getString(R.string.status_default_assistant_settings_failed))
            }
        }
    }
}
