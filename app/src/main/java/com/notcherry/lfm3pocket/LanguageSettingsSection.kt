package com.notcherry.lfm3pocket

import android.widget.Button
import android.widget.LinearLayout

/**
 * Settings scroll section for the in-app language switcher and the model
 * reply language (see [AppLanguage]). Changing the app language recreates the
 * host with Settings reopened, mirroring the interface-size flow; changing
 * the reply language only repaints the segmented row.
 */
internal class LanguageSettingsSection(private val host: MainActivitySettingsHost) {
    private var systemButton: Button? = null
    private var englishButton: Button? = null
    private var polishButton: Button? = null
    private var replyAutoButton: Button? = null
    private var replyEnglishButton: Button? = null
    private var replyPolishButton: Button? = null

    fun mount(configuration: LinearLayout, ink: Int) {
        val section = StillwaterUi.settingsCard(
            configuration,
            host.getString(R.string.language_heading),
        )
        section.id = R.id.settings_language
        val title = host.label(host.getString(R.string.language_app_label), 16, ink)
        title.typeface = StillwaterUi.sansMedium(host.settingsActivity())
        StillwaterReadable.prepareWrappingLabel(title)
        section.addView(title)
        StillwaterUi.settingsHelp(section, host.getString(R.string.language_app_help))

        systemButton = languageButton(
            host.getString(R.string.language_system),
            R.id.settings_language_system,
        ) { applyAppLanguage(null) }
        englishButton = languageButton(
            host.getString(R.string.language_english),
            R.id.settings_language_english,
        ) { applyAppLanguage("en") }
        polishButton = languageButton(
            host.getString(R.string.language_polish),
            R.id.settings_language_polish,
        ) { applyAppLanguage("pl") }
        StillwaterReadable.addFlexibleButtonRow(
            section,
            host.settingsActivity(),
            48,
            systemButton,
            englishButton,
            polishButton,
        )

        val replyTitle = host.label(host.getString(R.string.language_reply_label), 16, ink)
        replyTitle.typeface = StillwaterUi.sansMedium(host.settingsActivity())
        replyTitle.setPadding(0, host.dp(16), 0, 0)
        StillwaterReadable.prepareWrappingLabel(replyTitle)
        section.addView(replyTitle)
        StillwaterUi.settingsHelp(section, host.getString(R.string.language_reply_help))

        replyAutoButton = languageButton(
            host.getString(R.string.language_reply_auto),
            R.id.settings_reply_language_auto,
        ) { applyReplyLanguage(null) }
        replyEnglishButton = languageButton(
            host.getString(R.string.language_english),
            R.id.settings_reply_language_english,
        ) { applyReplyLanguage("en") }
        replyPolishButton = languageButton(
            host.getString(R.string.language_polish),
            R.id.settings_reply_language_polish,
        ) { applyReplyLanguage("pl") }
        StillwaterReadable.addFlexibleButtonRow(
            section,
            host.settingsActivity(),
            48,
            replyAutoButton,
            replyEnglishButton,
            replyPolishButton,
        )
        syncControls()
    }

    private fun languageButton(title: String, id: Int, onClick: () -> Unit): Button {
        val button = host.button(title)
        button.id = id
        StillwaterUi.outlined(button)
        button.setOnClickListener { onClick() }
        return button
    }

    private fun applyAppLanguage(tag: String?) {
        if (tag == AppLanguage.selectedTag(host.settingsActivity())) {
            syncControls()
            return
        }
        AppLanguage.writeSelectedTag(host.settingsActivity(), tag)
        host.prepareSettingsRecreate()
    }

    private fun applyReplyLanguage(tag: String?) {
        AppLanguage.writeReplyTag(host.settingsActivity(), tag)
        syncControls()
    }

    private fun syncControls() {
        val selected = AppLanguage.selectedTag(host.settingsActivity())
        StillwaterUi.segmented(systemButton, selected == null)
        StillwaterUi.segmented(englishButton, selected == "en")
        StillwaterUi.segmented(polishButton, selected == "pl")
        val reply = AppLanguage.replyTag(host.settingsActivity())
        StillwaterUi.segmented(replyAutoButton, reply == null)
        StillwaterUi.segmented(replyEnglishButton, reply == "en")
        StillwaterUi.segmented(replyPolishButton, reply == "pl")
    }
}
