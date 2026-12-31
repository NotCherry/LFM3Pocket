package com.notcherry.lfm3pocket

import android.widget.Button
import android.widget.LinearLayout

/**
 * Settings scroll section for the in-app language switcher and the model
 * reply language (see [AppLanguage]). Changing the app language recreates the
 * host with Settings reopened, mirroring the interface-size flow; changing
 * the reply language only repaints the segmented row.
 *
 * Options are data-driven: adding a language is one [Option] row per list
 * (plus its string and id resources), keeping [mount] under the method-length
 * budget as hi lands.
 */
@Suppress("SpreadOperator") // Data-driven option rows spread into the vararg row builder.
internal class LanguageSettingsSection(private val host: MainActivitySettingsHost) {
    private data class Option(val labelRes: Int, val idRes: Int, val tag: String?)

    private data class RowSpec(val labelRes: Int, val helpRes: Int, val topPaddingDp: Int)

    private var appButtons: List<Pair<String?, Button>> = emptyList()
    private var replyButtons: List<Pair<String?, Button>> = emptyList()

    private companion object {
        const val MAX_OPTIONS_PER_ROW = 4
    }

    fun mount(configuration: LinearLayout, ink: Int) {
        val section = StillwaterSettingsLedger.flatSection(
            configuration,
            host.getString(R.string.language_heading),
        )
        section.id = R.id.settings_language
        appButtons = mountRow(
            section,
            ink,
            RowSpec(R.string.language_app_label, R.string.language_app_help, 0),
            options = listOf(
                Option(R.string.language_system, R.id.settings_language_system, null),
                Option(R.string.language_english, R.id.settings_language_english, "en"),
                Option(R.string.language_polish, R.id.settings_language_polish, "pl"),
                Option(R.string.language_spanish, R.id.settings_language_spanish, "es"),
                Option(R.string.language_portuguese, R.id.settings_language_portuguese, "pt-BR"),
                Option(R.string.language_german, R.id.settings_language_german, "de"),
            ),
            onPick = ::applyAppLanguage,
        )
        replyButtons = mountRow(
            section,
            ink,
            RowSpec(R.string.language_reply_label, R.string.language_reply_help, 16),
            options = listOf(
                Option(R.string.language_reply_auto, R.id.settings_reply_language_auto, null),
                Option(R.string.language_english, R.id.settings_reply_language_english, "en"),
                Option(R.string.language_polish, R.id.settings_reply_language_polish, "pl"),
                Option(R.string.language_spanish, R.id.settings_reply_language_spanish, "es"),
                Option(R.string.language_portuguese, R.id.settings_reply_language_portuguese, "pt-BR"),
                Option(R.string.language_german, R.id.settings_reply_language_german, "de"),
            ),
            onPick = ::applyReplyLanguage,
        )
        syncControls()
    }

    private fun mountRow(
        section: LinearLayout,
        ink: Int,
        spec: RowSpec,
        options: List<Option>,
        onPick: (String?) -> Unit,
    ): List<Pair<String?, Button>> {
        val title = host.label(host.getString(spec.labelRes), 16, ink)
        title.typeface = StillwaterUi.sansMedium(host.settingsActivity())
        if (spec.topPaddingDp > 0) title.setPadding(0, host.dp(spec.topPaddingDp), 0, 0)
        StillwaterReadable.prepareWrappingLabel(title)
        section.addView(title)
        StillwaterUi.settingsHelp(section, host.getString(spec.helpRes))
        val buttons = options.map { option ->
            option.tag to languageButton(host.getString(option.labelRes), option.idRes) {
                onPick(option.tag)
            }
        }
        val rowCount = (buttons.size + MAX_OPTIONS_PER_ROW - 1) / MAX_OPTIONS_PER_ROW
        val chunkSize = (buttons.size + rowCount - 1) / rowCount
        buttons.chunked(chunkSize).forEach { chunk ->
            StillwaterReadable.addFlexibleButtonRow(
                section,
                host.settingsActivity(),
                48,
                *chunk.map { it.second }.toTypedArray(),
            )
        }
        return buttons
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
        appButtons.forEach { (tag, button) -> StillwaterUi.segmented(button, selected == tag) }
        val reply = AppLanguage.replyTag(host.settingsActivity())
        replyButtons.forEach { (tag, button) -> StillwaterUi.segmented(button, reply == tag) }
    }
}
