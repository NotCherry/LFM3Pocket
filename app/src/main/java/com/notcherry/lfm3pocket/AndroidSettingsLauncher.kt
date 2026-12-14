package com.notcherry.lfm3pocket

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings

/** Android adapter for the fixed settings-page allowlist. */
class AndroidSettingsLauncher(context: Context?) : SettingsPageController.Launcher {
    private val context: Context?

    init {
        var resolved = context
        if (context != null) {
            @Suppress("TooGenericExceptionCaught")
            try {
                val application = context.applicationContext
                if (application != null) resolved = application
            } catch (_: RuntimeException) {
                // Keep dependency-factory contract tests and unattached previews fail-closed.
            }
        }
        this.context = resolved
    }

    override fun open(page: SettingsPageController.Page?) {
        val currentContext = checkNotNull(context) { "Android context is unavailable" }
        try {
            currentContext.startActivity(createIntent(page))
        } catch (_: ActivityNotFoundException) {
            throw SettingsPageController.NoSettingsPageException()
        }
    }

    companion object {
        @JvmStatic
        fun createIntent(page: SettingsPageController.Page?): Intent {
            val action = when (requireNotNull(page) { "Missing settings page" }) {
                SettingsPageController.Page.WIFI -> Settings.ACTION_WIFI_SETTINGS
                SettingsPageController.Page.BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS
                SettingsPageController.Page.SOUND -> Settings.ACTION_SOUND_SETTINGS
                SettingsPageController.Page.DISPLAY -> Settings.ACTION_DISPLAY_SETTINGS
                SettingsPageController.Page.APPLICATION -> Settings.ACTION_APPLICATION_SETTINGS
            }
            return Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
