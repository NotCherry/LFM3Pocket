package com.notcherry.lfm3pocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.notcherry.lfm3pocket.telemetry.TelemetryConfigStore
import com.notcherry.lfm3pocket.telemetry.TelemetryHub
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Zero-ADB Developer Mode & Live Monitoring settings card (ADR 0067).
 *
 * Mounted inside Advanced Settings via {@link CrashLogSettingsSection} so {@link MainActivity}
 * gains zero net lines. Uses strictly {@link StillwaterUi} / {@link StillwaterReadable} tokens
 * (zero ad-hoc hex colors; safe at {@code fontScale = 2.0} in both {@code en} and {@code pl}).
 */
internal class DeveloperModeSettingsSection(
    private val ui: SettingsUiFactory,
    private val deviceInfo: Supplier<DiagnosticsReportBuilder.DeviceInfo>?,
    private val runOnUiThread: Consumer<Runnable>,
    private val chatStatus: Consumer<CharSequence>,
) {
    private var statusLabel: TextView? = null
    private var topicInput: EditText? = null

    fun mount(configuration: LinearLayout, ink: Int, inkMuted: Int) {
        val activity = ui.settingsActivity()
        val card = StillwaterUi.settingsCard(configuration, ui.getString(R.string.settings_dev_monitoring_heading))
        StillwaterUi.settingsHelp(card, ui.getString(R.string.settings_dev_monitoring_body))

        val status = ui.label("", 13, ink)
        status.id = R.id.settings_dev_monitoring_status
        StillwaterUi.styleCodeBlock(status)
        val statusLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        statusLp.topMargin = ui.dp(4)
        statusLp.bottomMargin = ui.dp(8)
        card.addView(status, statusLp)
        statusLabel = status
        refreshStatus()

        val sendSnapshot = ui.button(ui.getString(R.string.settings_dev_ntfy_snapshot))
        sendSnapshot.id = R.id.settings_dev_ntfy_snapshot
        StillwaterUi.accentOutlined(sendSnapshot)
        sendSnapshot.setOnClickListener {
            sendSnapshot.isEnabled = false
            chatStatus.accept(ui.getString(R.string.settings_dev_ntfy_sending))
            val info = deviceInfo?.get()
            val crashTail = CrashLog.read(activity)
            TelemetryHub.sendSnapshotNowAsync(activity, info, crashTail) { ok, detail ->
                runOnUiThread.accept(Runnable {
                    sendSnapshot.isEnabled = true
                    refreshStatus()
                    chatStatus.accept(
                        if (ok) ui.getString(R.string.settings_dev_ntfy_sent, detail)
                        else ui.getString(R.string.settings_dev_ntfy_queued, detail),
                    )
                })
            }
        }

        val copyChatBundle = ui.button(ui.getString(R.string.settings_dev_copy_chat_bundle))
        copyChatBundle.id = R.id.settings_dev_copy_chat_bundle
        StillwaterUi.outlined(copyChatBundle)
        copyChatBundle.setOnClickListener {
            val bundle = TelemetryHub.buildCloudChatBundle(
                activity,
                deviceInfo?.get(),
                CrashLog.read(activity),
            )
            copyToClipboard(activity, "Hanami cloud-chat diagnostics", bundle)
            chatStatus.accept(ui.getString(R.string.settings_dev_chat_bundle_copied))
        }
        StillwaterReadable.addFlexibleButtonRow(card, activity, 48, sendSnapshot, copyChatBundle)

        val selfCheck = ui.button(ui.getString(R.string.settings_dev_self_check))
        selfCheck.id = R.id.settings_dev_self_check
        StillwaterUi.outlined(selfCheck)
        selfCheck.setOnClickListener {
            selfCheck.isEnabled = false
            chatStatus.accept(ui.getString(R.string.settings_dev_self_check_running))
            TelemetryHub.runHealthSelfCheckAsync(activity, deviceInfo?.get()) { ok, detail ->
                runOnUiThread.accept(Runnable {
                    selfCheck.isEnabled = true
                    refreshStatus()
                    chatStatus.accept(
                        if (ok) ui.getString(R.string.settings_dev_self_check_sent, detail)
                        else ui.getString(R.string.settings_dev_ntfy_queued, detail),
                    )
                })
            }
        }

        val testPing = ui.button(ui.getString(R.string.settings_dev_ntfy_ping))
        testPing.id = R.id.settings_dev_ntfy_ping
        StillwaterUi.outlined(testPing)
        testPing.setOnClickListener {
            testPing.isEnabled = false
            chatStatus.accept(ui.getString(R.string.settings_dev_ntfy_sending))
            TelemetryHub.sendTestPingAsync(activity) { ok, detail ->
                runOnUiThread.accept(Runnable {
                    testPing.isEnabled = true
                    refreshStatus()
                    chatStatus.accept(
                        if (ok) ui.getString(R.string.settings_dev_ntfy_sent, detail)
                        else ui.getString(R.string.settings_dev_ntfy_queued, detail),
                    )
                })
            }
        }
        StillwaterReadable.addFlexibleButtonRow(card, activity, 48, selfCheck, testPing)

        val topicHint = ui.label(ui.getString(R.string.settings_dev_ntfy_topic_label), 13, inkMuted)
        StillwaterReadable.prepareWrappingLabel(topicHint)
        val hintLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        hintLp.topMargin = ui.dp(8)
        card.addView(topicHint, hintLp)

        val input = EditText(activity)
        input.id = R.id.settings_dev_ntfy_topic_input
        input.hint = ui.getString(R.string.settings_dev_ntfy_topic_hint)
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        input.isSingleLine = true
        StillwaterUi.styleInput(input)
        val cfg = TelemetryHub.configStore(activity)
        if (cfg.hasCustomTopicOverride()) {
            input.setText(cfg.activeTopic())
        }
        val inputLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        inputLp.topMargin = ui.dp(4)
        inputLp.bottomMargin = ui.dp(6)
        card.addView(input, inputLp)
        topicInput = input

        val saveTopic = ui.button(ui.getString(R.string.settings_dev_ntfy_topic_save))
        saveTopic.id = R.id.settings_dev_ntfy_topic_save
        StillwaterUi.outlined(saveTopic)
        saveTopic.setOnClickListener {
            val raw = input.text?.toString().orEmpty()
            val saved = TelemetryHub.configStore(activity).setTopicOverride(raw)
            if (saved == null) {
                chatStatus.accept(ui.getString(R.string.settings_dev_ntfy_topic_invalid))
            } else {
                input.setText(saved)
                refreshStatus()
                chatStatus.accept(ui.getString(R.string.settings_dev_ntfy_topic_saved, saved))
            }
        }

        val resetTopic = ui.button(ui.getString(R.string.settings_dev_ntfy_topic_reset))
        resetTopic.id = R.id.settings_dev_ntfy_topic_reset
        StillwaterUi.outlined(resetTopic)
        resetTopic.setOnClickListener {
            TelemetryHub.configStore(activity).clearTopicOverride()
            input.setText("")
            refreshStatus()
            chatStatus.accept(ui.getString(R.string.settings_dev_ntfy_topic_reset_done))
        }
        StillwaterReadable.addFlexibleButtonRow(card, activity, 48, saveTopic, resetTopic)
    }

    fun refreshStatus() {
        val label = statusLabel ?: return
        val activity = ui.settingsActivity()
        val cfg = TelemetryHub.configStore(activity)
        val pending = TelemetryHub.pendingOutboxCount()
        val lastMs = cfg.lastPushTimestampMs()
        val lastStr = if (lastMs > 0L) {
            val fmt = SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val state = if (cfg.lastPushSucceeded()) "OK" else "RETRY"
            "${fmt.format(Date(lastMs))}Z ($state · ${cfg.lastPushDetail()})"
        } else {
            "none yet"
        }
        val secFlags = TelemetryHub.securityDetector.currentFlags()
        val text = buildString {
            append("Channel: https://ntfy.sh/").append(cfg.maskedTopic())
            if (cfg.hasCustomTopicOverride()) append(" (custom)")
            append('\n')
            append("Install ID: ").append(cfg.installIdHash())
                .append(" · Sent: ").append(cfg.totalPushedCount())
                .append(" · Queued: ").append(pending).append('\n')
            append("Last push: ").append(lastStr).append('\n')
            append("Health: ").append(TelemetryHub.healthRegistry.summaryLine()).append('\n')
            append("Security flags: ").append(if (secFlags.isEmpty()) "none" else secFlags.joinToString(", "))
        }
        label.text = text
    }

    private fun copyToClipboard(context: Context, label: String, text: String) {
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        } catch (_: Throwable) {}
    }
}
