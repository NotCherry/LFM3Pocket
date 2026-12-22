package com.notcherry.lfm3pocket

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.function.Consumer

/**
 * How Hanami becomes the device default assistant.
 *
 * `RoleManager.ROLE_ASSISTANT` is declared `requestable="false"` in
 * PermissionController's roles.xml, so `createRequestRoleIntent` for it is a
 * dead end: RequestRoleActivity logs that the role is not requestable and
 * finishes immediately, which is exactly the "Set as default assistant does
 * nothing" defect Dawid reported. The only supported flow is the system
 * settings picker (Settings > Assist & voice input > Assist app, or
 * Default apps > Digital assistant app), where Hanami qualifies through
 * [HanamiVoiceInteractionService] (`supportsAssist=true` plus session and
 * recognition services) and the `ACTION_ASSIST` entry activity.
 */
object DefaultAssistantFlow {
    /**
     * Settings screens that can grant the assistant role, closest first.
     * Never a role-request intent: the assistant role is not requestable.
     */
    fun settingsActions(): List<String> = listOf(
        Settings.ACTION_VOICE_INPUT_SETTINGS,
        Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
        Settings.ACTION_SETTINGS,
    )

    /** True when Hanami currently holds the assistant role on this device. */
    fun isDefaultAssistant(context: Context): Boolean {
        val roles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.getSystemService(RoleManager::class.java)
        } else {
            null
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            roles != null && roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT)
        ) {
            roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)
        } else {
            // Pre-Q (and OEMs without the role): the secure setting names
            // the active voice-interaction component.
            val assistant = Settings.Secure.getString(
                context.contentResolver,
                "assistant",
            )
            val component = assistant?.let { ComponentName.unflattenFromString(it) }
            component?.packageName == context.packageName
        }
    }
}

/** Settings scroll row for choosing the device default assistant. */
class DefaultAssistantSettingsSection(
    private val ui: SettingsUiFactory,
    private val deps: Deps,
) {
    class Deps(
        @JvmField val launchActivity: Consumer<Intent>,
        @JvmField val chatStatus: Consumer<CharSequence>,
    )

    private var statusLabel: TextView? = null
    private var button: Button? = null

    fun mount(configuration: LinearLayout, inkMuted: Int) {
        val card = StillwaterUi.settingsCard(
            configuration,
            ui.getString(R.string.default_assistant_heading),
        )
        StillwaterUi.settingsHelp(card, ui.getString(R.string.default_assistant_help))
        val status = ui.label("", 13, inkMuted)
        status.id = R.id.settings_default_assistant_status
        StillwaterReadable.prepareWrappingLabel(status)
        card.addView(status)
        statusLabel = status
        val defaultAssistantButton = ui.button(ui.getString(R.string.default_assistant_button))
        defaultAssistantButton.id = R.id.settings_default_assistant
        StillwaterUi.outlined(defaultAssistantButton)
        defaultAssistantButton.setOnClickListener { openDefaultAssistantPicker() }
        StillwaterReadable.addFlexibleFullWidth(card, defaultAssistantButton, 48)
        button = defaultAssistantButton
        refreshStatus()
        // Returning from the system picker resumes this same activity and
        // view tree, so refresh the held state whenever the window regains
        // focus instead of showing the stale pre-picker state forever.
        card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                view.viewTreeObserver.addOnWindowFocusChangeListener { hasFocus ->
                    if (hasFocus) refreshStatus()
                }
            }

            override fun onViewDetachedFromWindow(view: View) = Unit
        })
    }

    private fun refreshStatus() {
        val activity = ui.settingsActivity()
        val held = runCatching { DefaultAssistantFlow.isDefaultAssistant(activity) }
            .getOrDefault(false)
        statusLabel?.text = ui.getString(
            if (held) {
                R.string.default_assistant_status_active
            } else {
                R.string.default_assistant_status_inactive
            },
        )
        button?.text = ui.getString(
            if (held) {
                R.string.default_assistant_button_active
            } else {
                R.string.default_assistant_button
            },
        )
    }

    private fun openDefaultAssistantPicker() {
        for (action in DefaultAssistantFlow.settingsActions()) {
            try {
                deps.launchActivity.accept(Intent(action))
                return
            } catch (_: ActivityNotFoundException) {
                // OEM without this settings screen: try the next one.
            } catch (_: SecurityException) {
                // OEM locks this settings screen: try the next one.
            }
        }
        deps.chatStatus.accept(ui.getString(R.string.status_default_assistant_settings_failed))
    }
}
