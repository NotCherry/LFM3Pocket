@file:Suppress(
    "LongMethod",
    "LongParameterList",
    "CyclomaticComplexMethod",
    "TooGenericExceptionCaught",
    "NestedBlockDepth",
    "MagicNumber",
    "SwallowedException",
)

package com.notcherry.lfm3pocket

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Card/row builders for [IntegrationsSettingsSection.mount], split out to keep
 * both files within the line budget. Builders only construct views in the
 * original order and hand them back for the section to retain; listeners
 * capture the same dependencies and callbacks the section used inline.
 */
internal object IntegrationsSettingsRows {
    class NotificationViews(
        val box: CheckBox?,
        val field: EditText?,
    )

    class ModelContainerViews(
        val container: LinearLayout,
        val status: TextView,
        val downloadButton: Button,
        val cancelButton: Button,
        val pickButton: Button,
        val clearButton: Button,
    )

    class TinyVocaViews(
        val box: CheckBox,
        val status: TextView,
        val downloadButton: Button,
        val cancelButton: Button,
        val removeButton: Button,
    )

    class SpeechViews(
        val omniButton: Button,
        val whistleButton: Button,
        val tsttButton: Button,
        val cactus: ModelContainerViews,
        val tstt: ModelContainerViews,
        val tinyVoca: TinyVocaViews,
    )

    fun mountToolsCard(
        configuration: LinearLayout,
        host: MainActivitySettingsHost,
        deps: IntegrationsSettingsSection.Deps,
        isBinding: () -> Boolean,
    ): CheckBox {
        val toolsCard = StillwaterUi.settingsCard(
            configuration,
            host.getString(R.string.tools_heading),
        )
        val networkToolsBox = CheckBox(host.settingsActivity())
        networkToolsBox.id = R.id.settings_network_tools
        networkToolsBox.setText(R.string.network_tools_label)
        StillwaterUi.styleCheck(networkToolsBox)
        networkToolsBox.setOnCheckedChangeListener { _, checked ->
            if (!isBinding()) {
                deps.preferences.get().setNetworkToolsEnabled(checked)
            }
        }
        toolsCard.addView(networkToolsBox)
        StillwaterUi.settingsHelp(toolsCard, host.getString(R.string.network_tools_help))
        return networkToolsBox
    }

    fun mountNotificationCard(
        configuration: LinearLayout,
        host: MainActivitySettingsHost,
        deps: IntegrationsSettingsSection.Deps,
        ink: Int,
        isBinding: () -> Boolean,
        saveAllowlist: () -> Unit,
    ): NotificationViews {
        val notifCard = StillwaterUi.settingsCard(
            configuration,
            host.getString(R.string.notification_access_heading),
        )
        val listenerDeclared = AndroidPermissionGate.isNotificationListenerComponentDeclared(
            host.settingsActivity(),
        )
        if (!listenerDeclared) {
            // Default GitHub / CI APKs omit NotificationListenerService so Play Protect
            // enhanced fraud protection does not hard-block internet sideloads (ADR 0029).
            StillwaterUi.settingsHelp(notifCard, host.getString(R.string.notification_access_unavailable))
            return NotificationViews(null, null)
        }
        val notificationAccessBox = CheckBox(host.settingsActivity())
        notificationAccessBox.id = R.id.settings_notification_access
        notificationAccessBox.setText(R.string.notification_access_enabled)
        StillwaterUi.styleCheck(notificationAccessBox)
        notificationAccessBox.setOnCheckedChangeListener { _, checked ->
            if (!isBinding()) {
                deps.preferences.get().setNotificationAccessEnabled(checked)
            }
        }
        notifCard.addView(notificationAccessBox)
        StillwaterUi.settingsHelp(notifCard, host.getString(R.string.notification_access_help))
        if (AndroidPermissionGate.hasRestrictedSideloadNotificationSettings(Build.VERSION.SDK_INT)) {
            StillwaterUi.settingsHelp(
                notifCard,
                host.getString(R.string.notification_access_restricted_settings_hint),
            )
        }

        val openNotificationAccessSettings =
            host.button(host.getString(R.string.notification_access_open_settings))
        openNotificationAccessSettings.id = R.id.settings_notification_open_system
        StillwaterUi.outlined(openNotificationAccessSettings)
        openNotificationAccessSettings.setOnClickListener {
            try {
                host.settingsActivity().startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } catch (e: Exception) {
                deps.chatStatus.accept(host.getString(R.string.status_notification_access_settings_failed))
            }
        }
        StillwaterReadable.addFlexibleFullWidth(notifCard, openNotificationAccessSettings, 48)

        StillwaterUi.settingsDivider(notifCard)

        val notificationAllowlistLabel =
            host.label(host.getString(R.string.notification_access_allowlist_label), 15, ink)
        notificationAllowlistLabel.typeface = StillwaterUi.sansMedium(host.settingsActivity())
        notificationAllowlistLabel.setPadding(0, 0, 0, host.dp(8))
        StillwaterReadable.prepareWrappingLabel(notificationAllowlistLabel)
        notifCard.addView(notificationAllowlistLabel)

        val notificationAllowlistField = EditText(host.settingsActivity())
        notificationAllowlistField.id = R.id.settings_notification_allowlist
        notificationAllowlistField.minLines = 3
        notificationAllowlistField.maxLines = 8
        notificationAllowlistField.gravity = Gravity.TOP or Gravity.START
        notificationAllowlistField.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        notificationAllowlistField.hint = host.getString(R.string.notification_access_allowlist_hint)
        StillwaterReadable.setTextSizeSp(notificationAllowlistField, 14f)
        notificationAllowlistField.typeface = StillwaterUi.mono(host.settingsActivity())
        StillwaterUi.styleBoxedInput(notificationAllowlistField)
        notificationAllowlistField.setHintTextColor(StillwaterUi.DISABLED)
        notifCard.addView(notificationAllowlistField, LinearLayout.LayoutParams(-1, -2))

        val saveNotificationAllowlist = host.button(host.getString(R.string.notification_access_save_allowlist))
        saveNotificationAllowlist.id = R.id.settings_notification_save_allowlist
        StillwaterUi.outlined(saveNotificationAllowlist)
        saveNotificationAllowlist.setOnClickListener { saveAllowlist() }
        StillwaterReadable.addFlexibleFullWidth(notifCard, saveNotificationAllowlist, 48)
        StillwaterUi.settingsHelp(notifCard, host.getString(R.string.notification_access_empty_allowlist))
        return NotificationViews(notificationAccessBox, notificationAllowlistField)
    }

    fun mountCalendarCard(
        configuration: LinearLayout,
        host: MainActivitySettingsHost,
        deps: IntegrationsSettingsSection.Deps,
        ink: Int,
        refreshCalendarStatus: () -> Unit,
    ): TextView {
        val calendarCard = StillwaterUi.settingsCard(
            configuration,
            host.getString(R.string.calendar_heading),
        )
        StillwaterUi.settingsHelp(calendarCard, host.getString(R.string.calendar_help))
        val calendarStatusText = host.label(host.getString(R.string.calendar_none_picked), 14, ink)
        calendarStatusText.id = R.id.settings_calendar_status
        calendarStatusText.setPadding(0, host.dp(2), 0, host.dp(8))
        StillwaterReadable.prepareWrappingLabel(calendarStatusText)
        calendarCard.addView(calendarStatusText)

        val calendarPickButton = host.button(host.getString(R.string.calendar_pick_button))
        calendarPickButton.id = R.id.settings_calendar_pick
        StillwaterUi.outlined(calendarPickButton)
        calendarPickButton.setOnClickListener { deps.pickCalendarTarget.run() }

        val calendarClearButton = host.button(host.getString(R.string.calendar_clear_button))
        calendarClearButton.id = R.id.settings_calendar_clear
        StillwaterUi.dangerOutlined(calendarClearButton)
        calendarClearButton.setOnClickListener {
            deps.preferences.get().setCalendarWriteTarget("", "")
            refreshCalendarStatus()
        }
        StillwaterReadable.addFlexibleButtonRow(
            calendarCard, host.settingsActivity(), 48,
            calendarPickButton, calendarClearButton,
        )
        return calendarStatusText
    }

    fun mountSpeechCard(
        configuration: LinearLayout,
        host: MainActivitySettingsHost,
        deps: IntegrationsSettingsSection.Deps,
        ink: Int,
        isBinding: () -> Boolean,
        paintSpeech: () -> Unit,
        paintTinyVoca: () -> Unit,
    ): SpeechViews {
        val speechCard = StillwaterUi.settingsCard(
            configuration,
            host.getString(R.string.speech_heading),
        )

        val speechInputLabel = host.label(host.getString(R.string.speech_input_mode_label), 16, ink)
        speechInputLabel.typeface = StillwaterUi.sansMedium(host.settingsActivity())
        StillwaterReadable.prepareWrappingLabel(speechInputLabel)
        speechCard.addView(speechInputLabel)
        StillwaterUi.settingsHelp(speechCard, host.getString(R.string.speech_input_mode_help))

        val speechInputOmniButton = host.button(host.getString(R.string.speech_input_omni))
        val speechInputWhistleButton = host.button(host.getString(R.string.speech_input_cactus_whistle))
        val speechInputTsttButton = host.button(host.getString(R.string.speech_input_tstt))
        speechInputTsttButton.id = R.id.settings_speech_input_tstt
        speechInputOmniButton.setOnClickListener {
            deps.preferences.get().setSpeechInputMode(SpeechInputMode.OMNI_AUDIO)
            paintSpeech()
            deps.updateControls.run()
        }
        speechInputWhistleButton.setOnClickListener {
            deps.preferences.get().setSpeechInputMode(SpeechInputMode.CACTUS_WHISTLE_STT)
            paintSpeech()
            deps.updateControls.run()
        }
        speechInputTsttButton.setOnClickListener {
            deps.preferences.get().setSpeechInputMode(SpeechInputMode.TSTT_STT)
            paintSpeech()
            deps.updateControls.run()
        }
        StillwaterReadable.addFlexibleButtonRow(
            speechCard, host.settingsActivity(), 48,
            speechInputOmniButton, speechInputWhistleButton, speechInputTsttButton,
        )

        val cactus = mountCactusContainer(speechCard, host, deps, ink, paintSpeech)
        val tstt = mountTsttContainer(speechCard, host, deps, ink, paintSpeech)

        StillwaterUi.settingsDivider(speechCard)

        val tinyVoca = mountTinyVocaRows(speechCard, host, deps, ink, isBinding, paintTinyVoca)
        return SpeechViews(
            speechInputOmniButton, speechInputWhistleButton, speechInputTsttButton,
            cactus, tstt, tinyVoca,
        )
    }

    private fun mountCactusContainer(
        speechCard: LinearLayout,
        host: MainActivitySettingsHost,
        deps: IntegrationsSettingsSection.Deps,
        ink: Int,
        paintSpeech: () -> Unit,
    ): ModelContainerViews {
        val container = LinearLayout(host.settingsActivity())
        container.orientation = LinearLayout.VERTICAL
        speechCard.addView(container, LinearLayout.LayoutParams(-1, -2))

        val status = host.label(host.getString(R.string.speech_input_cactus_status_missing), 13, ink)
        status.id = R.id.settings_cactus_whistle_status
        StillwaterUi.styleCodeBlock(status)
        StillwaterReadable.prepareWrappingLabel(status)
        val statusParams = LinearLayout.LayoutParams(-1, -2)
        statusParams.topMargin = host.dp(12)
        container.addView(status, statusParams)

        val downloadButton = host.button(host.getString(R.string.speech_input_cactus_download))
        downloadButton.id = R.id.settings_cactus_whistle_download
        StillwaterUi.outlined(downloadButton)
        downloadButton.setOnClickListener { deps.downloadCactusWhistleModel.run() }
        StillwaterReadable.addFlexibleFullWidth(container, downloadButton, 48)

        val cancelButton = host.button(host.getString(R.string.model_download_cancel))
        cancelButton.id = R.id.settings_cactus_whistle_cancel
        StillwaterUi.dangerOutlined(cancelButton)
        cancelButton.setOnClickListener {
            ModelDownloadManager.getInstance(host.settingsActivity()).cancel(ModelDownloadKind.CACTUS_WHISTLE)
            paintSpeech()
        }
        StillwaterReadable.addFlexibleFullWidth(container, cancelButton, 48)

        val pickButton = host.button(host.getString(R.string.speech_input_cactus_pick))
        pickButton.id = R.id.settings_cactus_whistle_pick
        StillwaterUi.outlined(pickButton)
        pickButton.setOnClickListener { deps.pickWhistleModel.run() }

        val clearButton = host.button(host.getString(R.string.speech_input_cactus_clear))
        clearButton.id = R.id.settings_cactus_whistle_clear
        StillwaterUi.dangerOutlined(clearButton)
        clearButton.setOnClickListener {
            deps.preferences.get().setCactusWhistleModelPath("")
            CactusWhistleModelStore(host.settingsActivity()).clear()
            CactusWhistleBridge.resetLoadedModel()
            paintSpeech()
            deps.updateControls.run()
        }
        StillwaterReadable.addFlexibleButtonRow(
            container, host.settingsActivity(), 48,
            pickButton, clearButton,
        )
        StillwaterUi.settingsHelp(container, host.getString(R.string.speech_input_cactus_help))
        return ModelContainerViews(container, status, downloadButton, cancelButton, pickButton, clearButton)
    }

    private fun mountTsttContainer(
        speechCard: LinearLayout,
        host: MainActivitySettingsHost,
        deps: IntegrationsSettingsSection.Deps,
        ink: Int,
        paintSpeech: () -> Unit,
    ): ModelContainerViews {
        val container = LinearLayout(host.settingsActivity())
        container.orientation = LinearLayout.VERTICAL
        speechCard.addView(container, LinearLayout.LayoutParams(-1, -2))

        val status = host.label(host.getString(R.string.speech_input_tstt_status_missing), 13, ink)
        status.id = R.id.settings_tstt_status
        StillwaterUi.styleCodeBlock(status)
        StillwaterReadable.prepareWrappingLabel(status)
        val statusParams = LinearLayout.LayoutParams(-1, -2)
        statusParams.topMargin = host.dp(12)
        container.addView(status, statusParams)

        val downloadButton = host.button(host.getString(R.string.speech_input_tstt_download))
        downloadButton.id = R.id.settings_tstt_download
        StillwaterUi.outlined(downloadButton)
        downloadButton.setOnClickListener { deps.downloadTsttModel.run() }
        StillwaterReadable.addFlexibleFullWidth(container, downloadButton, 48)

        val cancelButton = host.button(host.getString(R.string.model_download_cancel))
        cancelButton.id = R.id.settings_tstt_cancel
        StillwaterUi.dangerOutlined(cancelButton)
        cancelButton.setOnClickListener {
            ModelDownloadManager.getInstance(host.settingsActivity()).cancel(ModelDownloadKind.TSTT)
            paintSpeech()
        }
        StillwaterReadable.addFlexibleFullWidth(container, cancelButton, 48)

        val pickButton = host.button(host.getString(R.string.speech_input_tstt_pick))
        pickButton.id = R.id.settings_tstt_pick
        StillwaterUi.outlined(pickButton)
        pickButton.setOnClickListener { deps.pickTsttModel.run() }

        val clearButton = host.button(host.getString(R.string.speech_input_tstt_clear))
        clearButton.id = R.id.settings_tstt_clear
        StillwaterUi.dangerOutlined(clearButton)
        clearButton.setOnClickListener {
            deps.preferences.get().setTsttModelPath("")
            TsttModelStore(host.settingsActivity()).clear()
            TsttBridge.resetLoadedModel()
            paintSpeech()
            deps.updateControls.run()
        }
        StillwaterReadable.addFlexibleButtonRow(
            container, host.settingsActivity(), 48,
            pickButton, clearButton,
        )
        StillwaterUi.settingsHelp(container, host.getString(R.string.speech_input_tstt_help))
        return ModelContainerViews(container, status, downloadButton, cancelButton, pickButton, clearButton)
    }

    /** Vision card: optional Mirage perception model (issue #583 PR1). */
    fun mountVisionCard(
        configuration: LinearLayout,
        host: MainActivitySettingsHost,
        deps: IntegrationsSettingsSection.Deps,
        ink: Int,
        paintMirage: () -> Unit,
    ): ModelContainerViews {
        val visionCard = StillwaterUi.settingsCard(
            configuration,
            host.getString(R.string.vision_heading),
        )
        val container = LinearLayout(host.settingsActivity())
        container.orientation = LinearLayout.VERTICAL
        visionCard.addView(container, LinearLayout.LayoutParams(-1, -2))

        val title = host.label(host.getString(R.string.mirage_title), 15, ink)
        title.typeface = StillwaterUi.sansMedium(host.settingsActivity())
        title.setPadding(0, 0, 0, 0)
        StillwaterReadable.prepareWrappingLabel(title)
        container.addView(title)

        val status = host.label(host.getString(R.string.mirage_status_missing), 13, ink)
        status.id = R.id.settings_mirage_status
        StillwaterUi.styleCodeBlock(status)
        StillwaterReadable.prepareWrappingLabel(status)
        val statusParams = LinearLayout.LayoutParams(-1, -2)
        statusParams.topMargin = host.dp(8)
        container.addView(status, statusParams)

        val downloadButton = host.button(host.getString(R.string.mirage_download))
        downloadButton.id = R.id.settings_mirage_download
        StillwaterUi.outlined(downloadButton)
        downloadButton.setOnClickListener { deps.downloadMirageModel.run() }
        StillwaterReadable.addFlexibleFullWidth(container, downloadButton, 48)

        val cancelButton = host.button(host.getString(R.string.model_download_cancel))
        cancelButton.id = R.id.settings_mirage_cancel
        StillwaterUi.dangerOutlined(cancelButton)
        cancelButton.setOnClickListener {
            ModelDownloadManager.getInstance(host.settingsActivity()).cancel(ModelDownloadKind.MIRAGE)
            paintMirage()
        }
        StillwaterReadable.addFlexibleFullWidth(container, cancelButton, 48)

        val pickButton = host.button(host.getString(R.string.mirage_pick))
        pickButton.id = R.id.settings_mirage_pick
        StillwaterUi.outlined(pickButton)
        pickButton.setOnClickListener { deps.pickMirageModel.run() }

        val clearButton = host.button(host.getString(R.string.mirage_clear))
        clearButton.id = R.id.settings_mirage_clear
        StillwaterUi.dangerOutlined(clearButton)
        clearButton.setOnClickListener {
            deps.preferences.get().setCactusMirageModelPath("")
            CactusMirageModelStore(host.settingsActivity()).clear()
            CactusMirageBridge.resetLoadedModel()
            paintMirage()
            deps.updateControls.run()
        }
        StillwaterReadable.addFlexibleButtonRow(
            container, host.settingsActivity(), 48,
            pickButton, clearButton,
        )
        StillwaterUi.settingsHelp(container, host.getString(R.string.mirage_help))
        return ModelContainerViews(container, status, downloadButton, cancelButton, pickButton, clearButton)
    }

    private fun mountTinyVocaRows(
        speechCard: LinearLayout,
        host: MainActivitySettingsHost,
        deps: IntegrationsSettingsSection.Deps,
        ink: Int,
        isBinding: () -> Boolean,
        paintTinyVoca: () -> Unit,
    ): TinyVocaViews {
        val tinyVocaTtsBox = CheckBox(host.settingsActivity())
        tinyVocaTtsBox.id = R.id.settings_tiny_voca_tts
        tinyVocaTtsBox.setText(R.string.tiny_voca_tts_label)
        StillwaterUi.styleCheck(tinyVocaTtsBox)
        tinyVocaTtsBox.setOnCheckedChangeListener { _, checked ->
            if (!isBinding()) {
                deps.preferences.get().setTinyVocaEnglishTtsEnabled(checked)
                paintTinyVoca()
                deps.updateControls.run()
            }
        }
        speechCard.addView(tinyVocaTtsBox)
        StillwaterUi.settingsHelp(speechCard, host.getString(R.string.tiny_voca_tts_help))

        val tinyVocaStatus = host.label(host.getString(R.string.tiny_voca_status_missing), 13, ink)
        tinyVocaStatus.id = R.id.settings_tiny_voca_status
        StillwaterUi.styleCodeBlock(tinyVocaStatus)
        StillwaterReadable.prepareWrappingLabel(tinyVocaStatus)
        val vocaStatusParams = LinearLayout.LayoutParams(-1, -2)
        vocaStatusParams.topMargin = host.dp(6)
        speechCard.addView(tinyVocaStatus, vocaStatusParams)

        val tinyVocaDownloadButton = host.button(host.getString(R.string.tiny_voca_download))
        tinyVocaDownloadButton.id = R.id.settings_tiny_voca_download
        StillwaterUi.outlined(tinyVocaDownloadButton)
        tinyVocaDownloadButton.setOnClickListener { deps.downloadTinyVocaPack.run() }

        val tinyVocaRemoveButton = host.button(host.getString(R.string.tiny_voca_remove))
        tinyVocaRemoveButton.id = R.id.settings_tiny_voca_remove
        StillwaterUi.dangerOutlined(tinyVocaRemoveButton)
        tinyVocaRemoveButton.setOnClickListener {
            TinyVocaPackStore(host.settingsActivity()).clear()
            TinyVocaPhonemizerBridge.resetLoadedState()
            paintTinyVoca()
            deps.updateControls.run()
        }
        StillwaterReadable.addFlexibleButtonRow(
            speechCard, host.settingsActivity(), 48,
            tinyVocaDownloadButton, tinyVocaRemoveButton,
        )

        val tinyVocaCancelButton = host.button(host.getString(R.string.model_download_cancel))
        tinyVocaCancelButton.id = R.id.settings_tiny_voca_cancel
        StillwaterUi.dangerOutlined(tinyVocaCancelButton)
        tinyVocaCancelButton.setOnClickListener {
            ModelDownloadManager.getInstance(host.settingsActivity()).cancel(ModelDownloadKind.TINY_VOCA)
            paintTinyVoca()
        }
        StillwaterReadable.addFlexibleFullWidth(speechCard, tinyVocaCancelButton, 48)
        return TinyVocaViews(
            tinyVocaTtsBox, tinyVocaStatus, tinyVocaDownloadButton,
            tinyVocaCancelButton, tinyVocaRemoveButton,
        )
    }
}
