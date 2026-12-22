package com.notcherry.lfm3pocket

import android.app.AlertDialog
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.notcherry.lfm3pocket.telemetry.LocalTelemetryHub
import com.notcherry.lfm3pocket.telemetry.OptInTelemetryController
import com.notcherry.lfm3pocket.telemetry.TelemetryCategory
import com.notcherry.lfm3pocket.telemetry.TelemetrySeverity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ExecutorService
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Opt-in anonymous diagnostics & Developer Mode settings card (ADR 0069).
 *
 * Strictly OFF by default. Enabling requires confirming a Consent & Full JSON Preview dialog
 * displaying the exact redacted JSON payload (including crash log tail, breadcrumbs, and health).
 * Mounted via {@link CrashLogSettingsSection} so {@link MainActivity} gains zero net lines.
 */
internal class DeveloperModeSettingsSection(
    private val ui: SettingsUiFactory,
    private val deviceInfo: Supplier<DiagnosticsReportBuilder.DeviceInfo>?,
    private val ioWorker: ExecutorService,
    private val runOnUiThread: Consumer<Runnable>,
    private val chatStatus: Consumer<CharSequence>,
) {
    private var statusLabel: TextView? = null
    private var optInCheck: CheckBox? = null
    private var relayInput: EditText? = null
    private var sendSnapshotBtn: Button? = null
    private var selfCheckBtn: Button? = null
    private var suppressToggleCallback = false

    fun mount(configuration: LinearLayout, ink: Int, inkMuted: Int) {
        val activity = ui.settingsActivity()
        val card = StillwaterUi.settingsCard(configuration, ui.getString(R.string.settings_dev_monitoring_heading))
        StillwaterUi.settingsHelp(card, ui.getString(R.string.settings_dev_monitoring_body))

        val cfg = OptInTelemetryController.configStore(activity)
        val toggle = CheckBox(activity)
        toggle.id = R.id.settings_dev_opt_in_toggle
        toggle.text = ui.getString(R.string.settings_dev_opt_in_label)
        StillwaterUi.styleCheck(toggle)
        toggle.isChecked = cfg.isOptInEnabled()
        toggle.setOnCheckedChangeListener { _, isChecked ->
            if (suppressToggleCallback) return@setOnCheckedChangeListener
            if (isChecked) {
                setCheckedSilently(toggle, false)
                showConsentPreviewDialog(toggle)
            } else {
                OptInTelemetryController.setOptInEnabled(activity, false)
                refreshStatus()
                chatStatus.accept(ui.getString(R.string.settings_dev_opt_in_disabled))
            }
        }
        card.addView(toggle)
        optInCheck = toggle

        val status = ui.label("", 13, ink)
        status.id = R.id.settings_dev_monitoring_status
        StillwaterUi.styleCodeBlock(status)
        val statusLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        statusLp.topMargin = ui.dp(6)
        statusLp.bottomMargin = ui.dp(8)
        card.addView(status, statusLp)
        statusLabel = status

        val sendSnapshot = ui.button(ui.getString(R.string.settings_dev_relay_snapshot))
        sendSnapshot.id = R.id.settings_dev_relay_snapshot
        StillwaterUi.accentOutlined(sendSnapshot)
        sendSnapshot.setOnClickListener {
            sendSnapshot.isEnabled = false
            chatStatus.accept(ui.getString(R.string.settings_dev_relay_sending))
            ioWorker.execute {
                val info = runCatching { deviceInfo?.get() }.getOrNull()
                val crash = runCatching { CrashLog.read(activity) }.getOrDefault("")
                OptInTelemetryController.sendSnapshotNowAsync(activity, info, crash) { ok, detail ->
                    runOnUiThread.accept(Runnable {
                        if (activity.isFinishing || activity.isDestroyed) return@Runnable
                        refreshStatus()
                        chatStatus.accept(
                            if (ok) ui.getString(R.string.settings_dev_relay_sent, detail)
                            else ui.getString(R.string.settings_dev_relay_failed, detail),
                        )
                    })
                }
            }
        }
        sendSnapshotBtn = sendSnapshot

        val selfCheck = ui.button(ui.getString(R.string.settings_dev_self_check))
        selfCheck.id = R.id.settings_dev_self_check
        StillwaterUi.outlined(selfCheck)
        selfCheck.setOnClickListener {
            selfCheck.isEnabled = false
            chatStatus.accept(ui.getString(R.string.settings_dev_self_check_running))
            OptInTelemetryController.runHealthSelfCheckAsync(activity, deviceInfo?.get()) { ok, detail ->
                runOnUiThread.accept(Runnable {
                    refreshStatus()
                    chatStatus.accept(
                        if (ok) ui.getString(R.string.settings_dev_self_check_sent, detail)
                        else ui.getString(R.string.settings_dev_relay_failed, detail),
                    )
                })
            }
        }
        selfCheckBtn = selfCheck
        StillwaterReadable.addFlexibleButtonRow(card, activity, 48, sendSnapshot, selfCheck)

        val relayHint = ui.label(ui.getString(R.string.settings_dev_relay_url_label), 13, inkMuted)
        StillwaterReadable.prepareWrappingLabel(relayHint)
        val hintLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        hintLp.topMargin = ui.dp(8)
        card.addView(relayHint, hintLp)

        val input = EditText(activity)
        input.id = R.id.settings_dev_relay_url_input
        input.hint = ui.getString(R.string.settings_dev_relay_url_hint)
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        input.isSingleLine = true
        StillwaterUi.styleInput(input)
        if (cfg.hasCustomRelayUrlOverride()) {
            input.setText(cfg.activeRelayUrl())
        }
        val inputLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        inputLp.topMargin = ui.dp(4)
        inputLp.bottomMargin = ui.dp(6)
        card.addView(input, inputLp)
        relayInput = input

        val saveUrl = ui.button(ui.getString(R.string.settings_dev_relay_url_save))
        saveUrl.id = R.id.settings_dev_relay_url_save
        StillwaterUi.outlined(saveUrl)
        saveUrl.setOnClickListener {
            val saved = OptInTelemetryController.configStore(activity).setRelayUrlOverride(input.text?.toString())
            if (saved == null) {
                chatStatus.accept(ui.getString(R.string.settings_dev_relay_url_invalid))
            } else {
                input.setText(saved)
                refreshStatus()
                chatStatus.accept(ui.getString(R.string.settings_dev_relay_url_saved))
            }
        }

        val resetUrl = ui.button(ui.getString(R.string.settings_dev_relay_url_reset))
        resetUrl.id = R.id.settings_dev_relay_url_reset
        StillwaterUi.outlined(resetUrl)
        resetUrl.setOnClickListener {
            OptInTelemetryController.configStore(activity).clearRelayUrlOverride()
            input.setText("")
            refreshStatus()
            chatStatus.accept(ui.getString(R.string.settings_dev_relay_url_reset_done))
        }
        StillwaterReadable.addFlexibleButtonRow(card, activity, 48, saveUrl, resetUrl)

        refreshStatus()
    }

    fun refreshStatus() {
        val label = statusLabel ?: return
        val activity = ui.settingsActivity()
        val cfg = OptInTelemetryController.configStore(activity)
        val enabled = cfg.isOptInEnabled()
        val relayUrl = cfg.activeRelayUrl()
        sendSnapshotBtn?.isEnabled = enabled && relayUrl.isNotBlank()
        selfCheckBtn?.isEnabled = enabled && relayUrl.isNotBlank()

        val lastMs = cfg.lastPushTimestampMs()
        val lastStr = if (lastMs > 0L) {
            val fmt = SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val state = if (cfg.lastPushSucceeded()) "OK" else "ERR"
            "${fmt.format(Date(lastMs))}Z ($state · ${cfg.lastPushDetail()})"
        } else {
            ui.getString(R.string.settings_dev_status_none)
        }
        val stateLabel = ui.getString(
            if (enabled) R.string.settings_dev_status_on else R.string.settings_dev_status_off,
        )
        val relayLabel = relayUrl.ifBlank { ui.getString(R.string.settings_dev_status_unconfigured) }
        label.text = ui.getString(
            R.string.settings_dev_status_template,
            stateLabel,
            relayLabel,
            cfg.totalPushedCount(),
            OptInTelemetryController.pendingOutboxCount(),
            lastStr,
            LocalTelemetryHub.healthRegistry.summaryLine(),
        )
    }

    private fun showConsentPreviewDialog(toggle: CheckBox) {
        val activity = ui.settingsActivity()
        toggle.isEnabled = false
        OptInTelemetryController.buildConsentPreviewJsonAsync(
            context = activity,
            deviceInfoSupplier = { deviceInfo?.get() },
            crashLogSupplier = { CrashLog.read(activity) },
        ) { relayUrl, fullJson ->
            runOnUiThread.accept(Runnable {
                if (activity.isFinishing || activity.isDestroyed) return@Runnable
                toggle.isEnabled = true
                val targetLabel = relayUrl.ifBlank { ui.getString(R.string.settings_dev_status_unconfigured) }
                val scroll = ScrollView(activity)
                val container = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    val pad = ui.dp(16)
                    setPadding(pad, ui.dp(8), pad, ui.dp(8))
                }
                val intro = ui.label(
                    ui.getString(R.string.settings_dev_consent_body_intro) + "\n\n" +
                        ui.getString(R.string.settings_dev_consent_target_url, targetLabel),
                    14,
                    StillwaterUi.INK,
                )
                StillwaterReadable.prepareWrappingLabel(intro)
                container.addView(intro)

                val codeView = ui.label(fullJson, 12, StillwaterUi.INK)
                StillwaterUi.styleCodeBlock(codeView)
                val codeLp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                codeLp.topMargin = ui.dp(8)
                container.addView(codeView, codeLp)
                scroll.addView(container)

                val builder = AlertDialog.Builder(activity)
                    .setTitle(R.string.settings_dev_consent_title)
                    .setView(scroll)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.settings_dev_consent_confirm) { _, _ ->
                        OptInTelemetryController.setOptInEnabled(activity, true)
                        setCheckedSilently(toggle, true)
                        refreshStatus()
                        chatStatus.accept(ui.getString(R.string.settings_dev_opt_in_enabled))
                    }
                StillwaterUi.showDialog(builder)
            })
        }
    }

    private fun setCheckedSilently(box: CheckBox, checked: Boolean) {
        suppressToggleCallback = true
        box.isChecked = checked
        suppressToggleCallback = false
    }
}
