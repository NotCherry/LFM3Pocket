@file:Suppress(
    "LongMethod",
    "TooGenericExceptionCaught",
    "SwallowedException",
    "SpreadOperator",
) // mechanical conversion, pre-existing complexity

package com.notcherry.lfm3pocket

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Arrays
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Settings scroll section for viewing, exporting, and sharing sanitized on-device diagnostics,
 * processing traces, crash logs, one-tap GitHub issue reports, opt-in paste uploads, and the
 * zero-ADB local Wi-Fi log viewer.
 */
class CrashLogSettingsSection(
    private val ui: SettingsUiFactory,
    private val deps: Deps
) {
    class Deps(
        @JvmField val chatStatus: Consumer<CharSequence>,
        @JvmField val deviceInfo: Supplier<DiagnosticsReportBuilder.DeviceInfo>?,
        @JvmField val telemetry: Supplier<ProcessingTelemetry>?,
        @JvmField val localDiagnostics: Supplier<LocalDiagnostics>?,
        @JvmField val ioWorker: ExecutorService,
        @JvmField val runOnUiThread: Consumer<Runnable>
    )

    private lateinit var crashLogText: TextView
    private lateinit var lanUrlText: TextView
    private lateinit var lanToggleButton: Button
    private var lanServer: LanDiagnosticsServer? = null
    private var developerModeSection: DeveloperModeSettingsSection? = null

    fun mount(configuration: LinearLayout, ink: Int, inkMuted: Int) {
        val card = StillwaterUi.settingsCard(
            configuration,
            ui.getString(R.string.settings_crash_log_heading)
        )
        StillwaterUi.settingsHelp(card, ui.getString(R.string.settings_crash_log_body))

        crashLogText = ui.label(ui.getString(R.string.settings_crash_log_empty), 13, ink)
        crashLogText.id = R.id.settings_crash_log_text
        StillwaterUi.styleCodeBlock(crashLogText)
        val logParams = LinearLayout.LayoutParams(-1, -2)
        logParams.topMargin = ui.dp(4)
        logParams.bottomMargin = ui.dp(6)
        card.addView(crashLogText, logParams)

        val viewCrashLog = ui.button(ui.getString(R.string.settings_crash_log_view))
        viewCrashLog.id = R.id.settings_crash_log_view
        StillwaterUi.outlined(viewCrashLog)
        viewCrashLog.setOnClickListener {
            loadReportAsync(viewCrashLog) { _, report -> crashLogText.setText(report) }
        }

        val copyCrashLog = ui.button(ui.getString(R.string.settings_diag_copy_log))
        copyCrashLog.id = R.id.settings_diag_copy_log
        StillwaterUi.outlined(copyCrashLog)
        copyCrashLog.setOnClickListener {
            loadReportAsync(copyCrashLog) { _, report ->
                copyToClipboard("Hanami diagnostics report", report)
                deps.chatStatus.accept(ui.getString(R.string.settings_diag_copied))
            }
        }
        StillwaterReadable.addFlexibleButtonRow(
            card, ui.settingsActivity(), 48,
            viewCrashLog, copyCrashLog
        )

        val exportCrashLog = ui.button(ui.getString(R.string.settings_crash_log_export))
        exportCrashLog.id = R.id.settings_crash_log_export
        StillwaterUi.outlined(exportCrashLog)
        exportCrashLog.setOnClickListener {
            loadReportAsync(exportCrashLog) { act, body ->
                val share = Intent(Intent.ACTION_SEND)
                share.setType("text/plain")
                share.putExtra(Intent.EXTRA_SUBJECT, "Hanami diagnostics report")
                share.putExtra(Intent.EXTRA_TEXT, body)
                try {
                    act.startActivity(
                        Intent.createChooser(
                            share,
                            ui.getString(R.string.settings_crash_log_export)
                        )
                    )
                    deps.chatStatus.accept(ui.getString(R.string.settings_crash_log_exported))
                } catch (_: ActivityNotFoundException) {
                    deps.chatStatus.accept(ui.getString(R.string.attachment_no_viewer))
                }
            }
        }
        StillwaterReadable.addFlexibleFullWidth(card, exportCrashLog, 48)

        val githubIssue = ui.button(ui.getString(R.string.settings_diag_github_issue))
        githubIssue.id = R.id.settings_diag_github_issue
        StillwaterUi.accentOutlined(githubIssue)
        githubIssue.setOnClickListener { openGitHubIssueChooser() }

        val pasteAndIssue = ui.button(ui.getString(R.string.settings_diag_paste_issue))
        pasteAndIssue.id = R.id.settings_diag_paste_issue
        StillwaterUi.outlined(pasteAndIssue)
        pasteAndIssue.setOnClickListener { confirmAndUploadPaste(pasteAndIssue) }
        StillwaterReadable.addFlexibleButtonRow(
            card, ui.settingsActivity(), 48,
            githubIssue, pasteAndIssue
        )

        lanToggleButton = ui.button(ui.getString(R.string.settings_diag_lan_start))
        lanToggleButton.id = R.id.settings_diag_lan_toggle
        StillwaterUi.outlined(lanToggleButton)
        lanToggleButton.setOnClickListener { toggleLanViewer() }
        StillwaterReadable.addFlexibleFullWidth(card, lanToggleButton, 48)

        lanUrlText = ui.label("", 13, ink)
        lanUrlText.id = R.id.settings_diag_lan_url
        StillwaterUi.styleCodeBlock(lanUrlText)
        lanUrlText.visibility = View.GONE
        lanUrlText.setOnClickListener {
            val server = lanServer
            if (server != null && server.isRunning()) {
                copyToClipboard("Hanami Wi-Fi log URL", server.displayUrl())
                deps.chatStatus.accept(ui.getString(R.string.settings_diag_lan_copied))
            }
        }
        val lanParams = LinearLayout.LayoutParams(-1, -2)
        lanParams.topMargin = ui.dp(4)
        lanParams.bottomMargin = ui.dp(6)
        card.addView(lanUrlText, lanParams)

        val copyChatBundle = ui.button(ui.getString(R.string.settings_diag_copy_chat_bundle))
        copyChatBundle.id = R.id.settings_diag_copy_chat_bundle
        StillwaterUi.outlined(copyChatBundle)
        copyChatBundle.setOnClickListener {
            copyChatBundle.setEnabled(false)
            deps.ioWorker.execute {
                var bundle: String
                try {
                    val info = deps.deviceInfo?.get()
                    bundle = com.notcherry.lfm3pocket.telemetry.LocalTelemetryHub
                        .buildHealthCrashBundle(
                            ui.settingsActivity(), info, CrashLog.read(ui.settingsActivity())
                        )
                } catch (e: Throwable) {
                    bundle = "Diagnostics unavailable."
                }
                val finalBundle = bundle
                deps.runOnUiThread.accept {
                    val act = ui.settingsActivity()
                    if (act.isFinishing || act.isDestroyed) return@accept
                    copyChatBundle.setEnabled(true)
                    copyToClipboard("Hanami diagnostics bundle", finalBundle)
                    deps.chatStatus.accept(
                        ui.getString(R.string.settings_diag_chat_bundle_copied)
                    )
                }
            }
        }
        StillwaterReadable.addFlexibleFullWidth(card, copyChatBundle, 48)

        val clearCrashLog = ui.button(ui.getString(R.string.settings_crash_log_clear))
        clearCrashLog.id = R.id.settings_crash_log_clear
        StillwaterUi.dangerOutlined(clearCrashLog)
        clearCrashLog.setOnClickListener {
            val act = ui.settingsActivity()
            if (act.isFinishing || act.isDestroyed) return@setOnClickListener
            val builder = AlertDialog.Builder(act)
                .setTitle(R.string.settings_crash_log_clear)
                .setMessage(R.string.settings_crash_log_body)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.settings_crash_log_clear) { _, _ ->
                    CrashLog.clear(act)
                    val t = deps.telemetry?.get()
                    if (t != null) t.clear()
                    com.notcherry.lfm3pocket.telemetry.LocalTelemetryHub
                        .clearAllLocalDiagnostics()
                    com.notcherry.lfm3pocket.telemetry.OptInTelemetryController.clearOutbox()
                    crashLogText.setText(ui.getString(R.string.settings_crash_log_empty))
                    val section = developerModeSection
                    if (section != null) section.refreshStatus()
                }
            StillwaterUi.showDialog(builder)
        }
        StillwaterReadable.addFlexibleFullWidth(card, clearCrashLog, 48)

        val section = DeveloperModeSettingsSection(
            ui, deps.deviceInfo, deps.ioWorker, deps.runOnUiThread, deps.chatStatus
        )
        developerModeSection = section
        section.mount(configuration, ink, inkMuted)
    }

    fun dispose() {
        val server = lanServer
        if (server != null) {
            server.stop()
            lanServer = null
        }
    }

    private fun loadReportAsync(trigger: Button, onReady: (Activity, String) -> Unit) {
        trigger.setEnabled(false)
        deps.ioWorker.execute {
            val report = try {
                buildDiagnosticsReport()
            } catch (_: Throwable) {
                "Diagnostics unavailable."
            }
            deps.runOnUiThread.accept {
                val act = ui.settingsActivity()
                if (act.isFinishing || act.isDestroyed) return@accept
                trigger.setEnabled(true)
                onReady(act, report)
            }
        }
    }

    private fun buildDiagnosticsReport(): String {
        val crash = CrashLog.read(ui.settingsActivity())
        val t = deps.telemetry?.get()
        val traces: List<String> =
            if (t == null) Collections.emptyList() else t.recentLines(40)
        val diag = deps.localDiagnostics?.get()
        val ndjson = if (diag == null) "" else diag.toNdjson()
        val info = deps.deviceInfo?.get()
        return DiagnosticsReportBuilder.buildMarkdown(info, traces, ndjson, crash)
    }

    private fun openGitHubIssueChooser() {
        val info = deps.deviceInfo?.get()
        showGitHubIssueChooser(ui.settingsActivity(), info, deps.chatStatus)
    }

    private fun confirmAndUploadPaste(triggerButton: Button) {
        triggerButton.setEnabled(false)
        deps.ioWorker.execute {
            val report = try {
                buildDiagnosticsReport()
            } catch (_: Throwable) {
                "Diagnostics unavailable."
            }
            val info = try {
                deps.deviceInfo?.get()
            } catch (_: Throwable) {
                null
            }
            deps.runOnUiThread.accept {
                val act = ui.settingsActivity()
                if (act.isFinishing || act.isDestroyed) return@accept
                triggerButton.setEnabled(true)
                val preview =
                    if (report.length > 1400) {
                        report.substring(0, 1400) + "\n…(truncated preview)"
                    } else {
                        report
                    }
                val builder = AlertDialog.Builder(act)
                    .setTitle(R.string.settings_diag_paste_confirm_title)
                    .setMessage(act.getString(R.string.settings_diag_paste_confirm_body, preview))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.settings_diag_paste_confirm_ok, { _, _ ->
                        triggerButton.setEnabled(false)
                        deps.chatStatus.accept(ui.getString(R.string.settings_diag_paste_uploading))
                        deps.ioWorker.execute {
                            var pasteUrl: String? = null
                            var failure: String? = null
                            try {
                                pasteUrl = DiagnosticsPasteUploader.upload(report)
                            } catch (e: Throwable) {
                                failure = if (e.message == null) e.toString() else e.message
                            }
                            val uploadedUrl = pasteUrl
                            val uploadError = failure
                            deps.runOnUiThread.accept {
                                val uiAct = ui.settingsActivity()
                                if (uiAct.isFinishing || uiAct.isDestroyed) return@accept
                                triggerButton.setEnabled(true)
                                if (uploadError != null || uploadedUrl == null) {
                                    deps.chatStatus.accept(
                                        uiAct.getString(
                                            R.string.settings_diag_paste_failed,
                                            if (uploadError == null) "unknown error" else uploadError
                                        )
                                    )
                                } else {
                                    copyToClipboard("Hanami diagnostics URL", uploadedUrl)
                                    val issueUrl = GitHubIssueUrlBuilder.buildUrl(
                                        GitHubIssueUrlBuilder.IssueKind.BUG_WITH_PASTE,
                                        info,
                                        uploadedUrl
                                    )
                                    openBrowserUrl(uiAct, issueUrl, deps.chatStatus)
                                    deps.chatStatus.accept(
                                        uiAct.getString(
                                            R.string.settings_diag_paste_uploaded, uploadedUrl
                                        )
                                    )
                                }
                            }
                        }
                    })
                StillwaterUi.showDialog(builder)
            }
        }
    }

    private fun toggleLanViewer() {
        val existingServer = lanServer
        if (existingServer != null && existingServer.isRunning()) {
            existingServer.stop()
            lanServer = null
            lanToggleButton.setText(ui.getString(R.string.settings_diag_lan_start))
            lanUrlText.visibility = View.GONE
            deps.chatStatus.accept(ui.getString(R.string.settings_diag_lan_stopped))
            return
        }
        lanToggleButton.setEnabled(false)
        deps.ioWorker.execute {
            val server = LanDiagnosticsServer(
                { buildDiagnosticsReport() },
                {
                    val diag = deps.localDiagnostics?.get()
                    if (diag == null) "" else diag.toNdjson()
                }
            )
            var startedUrl: String? = null
            var failure: Throwable? = null
            try {
                startedUrl = server.start()
            } catch (e: Throwable) {
                server.stop()
                failure = e
            }
            val finalUrl = startedUrl
            val finalError = failure
            deps.runOnUiThread.accept {
                val act = ui.settingsActivity()
                if (act.isFinishing || act.isDestroyed) {
                    server.stop()
                    return@accept
                }
                lanToggleButton.setEnabled(true)
                if (finalError != null || finalUrl == null) {
                    deps.chatStatus.accept(
                        ui.getString(R.string.status_wifi_log_viewer_failed, finalError?.message)
                    )
                } else {
                    lanServer = server
                    lanToggleButton.setText(ui.getString(R.string.settings_diag_lan_stop))
                    lanUrlText.setText(act.getString(R.string.settings_diag_lan_hint, finalUrl))
                    lanUrlText.visibility = View.VISIBLE
                    copyToClipboard("Hanami Wi-Fi log URL", finalUrl)
                    deps.chatStatus.accept(ui.getString(R.string.settings_diag_lan_copied))
                }
            }
        }
    }

    private fun copyToClipboard(label: String, text: String) {
        try {
            val cm = ui.settingsActivity()
                .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager?
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text))
        } catch (ignored: Throwable) {
        }
    }

    companion object {
        @JvmStatic
        fun collectDeviceInfo(
            activity: Activity?,
            modelPath: String?,
            projectorLoaded: Boolean,
            settings: InferenceSettings?
        ): DiagnosticsReportBuilder.DeviceInfo {
            var appVersion = "unknown"
            try {
                val pi = activity?.let {
                    it.packageManager?.getPackageInfo(it.packageName, 0)
                }
                val versionName = pi?.versionName
                if (versionName != null) appVersion = versionName
            } catch (ignored: Throwable) {
            }
            var nativeBuild = ""
            try {
                nativeBuild = NativeBridge.nativeBuildInfo()
            } catch (ignored: Throwable) {
            }
            val limitSummary = formatInferenceLimits(settings)
            val supportedAbis = Build.SUPPORTED_ABIS
            val abis =
                if (supportedAbis == null) {
                    ""
                } else {
                    supportedAbis.joinToString(", ")
                }
            val modelLabel = "${Build.MANUFACTURER} ${Build.MODEL}"
            val pageSizeBytes = queryPageSizeBytes()
            return DiagnosticsReportBuilder.DeviceInfo(
                appVersion,
                modelLabel.trim { it <= ' ' },
                Build.VERSION.SDK_INT,
                if (Build.VERSION.RELEASE == null) "" else Build.VERSION.RELEASE,
                pageSizeBytes,
                abis,
                CpuTopology.cpuIsaSummary(),
                nativeBuild,
                modelPath,
                projectorLoaded,
                limitSummary,
                DeviceResourceMonitor.sample(activity)
            )
        }

        @JvmStatic
        fun formatInferenceLimits(settings: InferenceSettings?): String {
            val limits = settings ?: InferenceSettings.DEFAULT
            return formatInferenceLimitsWithBatch(
                limits,
                CpuTopology.recommendedBatchThreads(limits.threads)
            )
        }

        @JvmStatic
        fun formatInferenceLimits(
            settings: InferenceSettings?,
            logicalProcessors: Int
        ): String {
            val limits = settings ?: InferenceSettings.DEFAULT
            val batchThreads =
                CpuTopology.recommendedBatchThreads(limits.threads, logicalProcessors)
            return formatInferenceLimitsWithBatch(limits, batchThreads)
        }

        private fun formatInferenceLimitsWithBatch(
            limits: InferenceSettings,
            batchThreads: Int
        ): String {
            return "ctx=" + limits.contextTokens +
                ", threads=" + limits.threads +
                ", batchThreads(recommended)=" + batchThreads +
                ", maxTokens=" + limits.maxTokens +
                ", promptLookup=" + limits.promptLookup +
                ", reasoning=" + limits.reasoningLevel.wireName() +
                ", gpuOffload=" + limits.gpuOffload +
                ", gpuBackend=" + limits.gpuBackend.wireName()
        }

        @JvmStatic
        fun queryPageSizeBytes(): Int {
            try {
                val sz = android.system.Os.sysconf(
                    android.system.OsConstants._SC_PAGESIZE
                )
                return if (sz > 0 && sz <= Int.MAX_VALUE) sz.toInt() else 0
            } catch (ignored: Throwable) {
                return 0
            }
        }

        @JvmStatic
        fun showGitHubIssueChooser(
            activity: Activity?,
            deviceInfo: DiagnosticsReportBuilder.DeviceInfo?,
            statusSink: Consumer<CharSequence>?
        ) {
            if (activity == null) return
            val options = arrayOf<CharSequence>(
                activity.getString(R.string.settings_diag_issue_type_idea),
                activity.getString(R.string.settings_diag_issue_type_bug),
                activity.getString(R.string.settings_diag_issue_type_device),
                activity.getString(R.string.settings_diag_issue_type_blank)
            )
            val kinds = arrayOf(
                GitHubIssueUrlBuilder.IssueKind.FEATURE_IDEA,
                GitHubIssueUrlBuilder.IssueKind.BUG_DEVICE_INFO,
                GitHubIssueUrlBuilder.IssueKind.DEVICE_COMPATIBILITY,
                GitHubIssueUrlBuilder.IssueKind.BLANK
            )
            val builder = AlertDialog.Builder(activity)
                .setTitle(R.string.settings_diag_issue_picker_title)
                .setItems(options, { _, which ->
                    if (which >= 0 && which < kinds.size) {
                        val url = GitHubIssueUrlBuilder.buildUrl(
                            kinds[which], deviceInfo, null
                        )
                        openBrowserUrl(activity, url, statusSink)
                        if (statusSink != null) {
                            statusSink.accept(
                                activity.getString(
                                    R.string.settings_diag_github_opened
                                )
                            )
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
            StillwaterUi.showDialog(builder)
        }

        private fun openBrowserUrl(
            activity: Activity,
            url: String,
            statusSink: Consumer<CharSequence>?
        ) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                activity.startActivity(intent)
            } catch (e: Throwable) {
                if (statusSink != null) {
                    statusSink.accept(activity.getString(R.string.status_browser_open_failed, e.message))
                }
            }
        }
    }
}
