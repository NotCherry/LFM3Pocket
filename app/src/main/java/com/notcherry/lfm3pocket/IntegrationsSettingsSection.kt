@file:Suppress(
    "LongMethod",
    "TooManyFunctions",
    "CyclomaticComplexMethod",
    "ReturnCount",
    "NestedBlockDepth",
    "ComplexCondition",
    "LongParameterList",
    "UnusedParameter",
)

package com.notcherry.lfm3pocket

import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.LinkedHashSet
import java.util.function.Consumer
import java.util.function.Supplier

/** Settings scroll section for network tools, notifications, calendar, and speech integrations. */
class IntegrationsSettingsSection(
    private val host: MainActivitySettingsHost,
    private val deps: Deps,
) {
    class Deps(
        @JvmField val preferences: Supplier<RuntimePreferences>,
        @JvmField val updateControls: Runnable,
        @JvmField val pickCalendarTarget: Runnable,
        @JvmField val pickWhistleModel: Runnable,
        @JvmField val downloadCactusWhistleModel: Runnable,
        @JvmField val pickMirageModel: Runnable,
        @JvmField val downloadMirageModel: Runnable,
        @JvmField val pickTsttModel: Runnable,
        @JvmField val downloadTsttModel: Runnable,
        @JvmField val downloadTinyVocaPack: Runnable,
        @JvmField val runOnUiThread: Consumer<Runnable>,
        @JvmField val chatStatus: Consumer<CharSequence>,
    )

    private var bindingFields = false
    private var networkToolsBox: CheckBox? = null
    private var notificationAccessBox: CheckBox? = null
    private var notificationAllowlistField: EditText? = null
    private var calendarStatusText: TextView? = null
    private var tinyVocaTtsBox: CheckBox? = null
    private var tinyVocaStatus: TextView? = null
    private var tinyVocaDownloadButton: Button? = null
    private var tinyVocaCancelButton: Button? = null
    private var tinyVocaRemoveButton: Button? = null
    private var speechInputOmniButton: Button? = null
    private var speechInputWhistleButton: Button? = null
    private var speechInputTsttButton: Button? = null
    private var speechInputCactusContainer: LinearLayout? = null
    private var speechInputCactusStatus: TextView? = null
    private var speechInputCactusDownloadButton: Button? = null
    private var speechInputCactusCancelButton: Button? = null
    private var speechInputCactusPickButton: Button? = null
    private var speechInputCactusClearButton: Button? = null
    private var mirageStatus: TextView? = null
    private var mirageDownloadButton: Button? = null
    private var mirageCancelButton: Button? = null
    private var miragePickButton: Button? = null
    private var mirageClearButton: Button? = null
    private var speechInputTsttContainer: LinearLayout? = null
    private var speechInputTsttStatus: TextView? = null
    private var speechInputTsttDownloadButton: Button? = null
    private var speechInputTsttCancelButton: Button? = null
    private var speechInputTsttPickButton: Button? = null
    private var speechInputTsttClearButton: Button? = null

    private val cactusWhistleDownloadUiCallback: CactusWhistleModelDownloader.UiCallbacks =
        object : CactusWhistleModelDownloader.UiCallbacks {
            override fun onProgress(name: String, written: Long, total: Long) {
                deps.runOnUiThread.accept {
                    speechInputCactusStatus?.let { status ->
                        val label = CactusWhistleModelDownloader.formatProgressLabel(name, written, total)
                        status.text = host.getString(R.string.speech_input_cactus_downloading, label)
                    }
                }
            }

            override fun onDone(modelFile: File) {
                deps.runOnUiThread.accept {
                    deps.preferences.get().setCactusWhistleModelPath(modelFile.absolutePath)
                    paintSpeechInputControls()
                    deps.updateControls.run()
                    deps.chatStatus.accept(host.getString(R.string.speech_input_cactus_status_ready))
                }
            }

            override fun onError(message: String) {
                deps.runOnUiThread.accept {
                    paintSpeechInputControls()
                    deps.chatStatus.accept(message)
                }
            }

            override fun onCancelled() {
                deps.runOnUiThread.accept {
                    paintSpeechInputControls()
                    deps.chatStatus.accept(host.getString(R.string.model_download_cancelled))
                }
            }
        }

    private val mirageDownloadUiCallback: CactusMirageModelDownloader.UiCallbacks =
        object : CactusMirageModelDownloader.UiCallbacks {
            override fun onProgress(name: String, written: Long, total: Long) {
                deps.runOnUiThread.accept {
                    mirageStatus?.let { status ->
                        val label = CactusMirageModelDownloader.formatProgressLabel(name, written, total)
                        status.text = host.getString(R.string.mirage_downloading, label)
                    }
                }
            }

            override fun onDone(modelFile: File) {
                deps.runOnUiThread.accept {
                    deps.preferences.get().setCactusMirageModelPath(modelFile.absolutePath)
                    paintMirageControls()
                    deps.updateControls.run()
                    deps.chatStatus.accept(host.getString(R.string.mirage_status_ready))
                }
            }

            override fun onError(message: String) {
                deps.runOnUiThread.accept {
                    paintMirageControls()
                    deps.chatStatus.accept(message)
                }
            }

            override fun onCancelled() {
                deps.runOnUiThread.accept {
                    paintMirageControls()
                    deps.chatStatus.accept(host.getString(R.string.model_download_cancelled))
                }
            }
        }

    private val tsttDownloadUiCallback: TsttModelDownloader.UiCallbacks =
        object : TsttModelDownloader.UiCallbacks {
            override fun onProgress(name: String, written: Long, total: Long) {
                deps.runOnUiThread.accept {
                    speechInputTsttStatus?.let { status ->
                        val label = CactusWhistleModelDownloader.formatProgressLabel(name, written, total)
                        status.text = host.getString(R.string.speech_input_cactus_downloading, label)
                    }
                }
            }

            override fun onDone(modelFile: File) {
                deps.runOnUiThread.accept {
                    deps.preferences.get().setTsttModelPath(modelFile.absolutePath)
                    paintSpeechInputControls()
                    deps.updateControls.run()
                    deps.chatStatus.accept(host.getString(R.string.speech_input_tstt_status_ready))
                }
            }

            override fun onError(message: String) {
                deps.runOnUiThread.accept {
                    paintSpeechInputControls()
                    deps.chatStatus.accept(message)
                }
            }

            override fun onCancelled() {
                deps.runOnUiThread.accept {
                    paintSpeechInputControls()
                    deps.chatStatus.accept(host.getString(R.string.model_download_cancelled))
                }
            }
        }

    private val tinyVocaDownloadUiCallback: TinyVocaPackDownloader.UiCallbacks =
        object : TinyVocaPackDownloader.UiCallbacks {
            override fun onProgress(name: String, written: Long, total: Long) {
                deps.runOnUiThread.accept {
                    tinyVocaStatus?.let { status ->
                        val label = CactusWhistleModelDownloader.formatProgressLabel(name, written, total)
                        status.text = host.getString(R.string.tiny_voca_downloading, label)
                    }
                }
            }

            override fun onDone() {
                deps.runOnUiThread.accept {
                    paintTinyVocaPackStatus()
                    deps.updateControls.run()
                    deps.chatStatus.accept(host.getString(R.string.tiny_voca_status_ready))
                }
            }

            override fun onError(message: String) {
                deps.runOnUiThread.accept {
                    paintTinyVocaPackStatus()
                    deps.chatStatus.accept(message)
                }
            }

            override fun onCancelled() {
                deps.runOnUiThread.accept {
                    paintTinyVocaPackStatus()
                    deps.chatStatus.accept(host.getString(R.string.model_download_cancelled))
                }
            }
        }

    fun bindDownloadUis() {
        CactusWhistleModelDownloader.bindUi(cactusWhistleDownloadUiCallback)
        CactusMirageModelDownloader.bindUi(mirageDownloadUiCallback)
        TsttModelDownloader.bindUi(tsttDownloadUiCallback)
        TinyVocaPackDownloader.bindUi(tinyVocaDownloadUiCallback)
        if (CactusWhistleModelDownloader.isDownloading() ||
            CactusMirageModelDownloader.isDownloading() ||
            TsttModelDownloader.isDownloading()
        ) {
            paintSpeechInputControls()
        }
        if (TinyVocaPackDownloader.isDownloading()) paintTinyVocaPackStatus()
        val pendingWhistleError: String? = CactusWhistleModelDownloader.consumePendingBackgroundError()
        if (pendingWhistleError != null) deps.chatStatus.accept(pendingWhistleError)
        val pendingMirageError: String? = CactusMirageModelDownloader.consumePendingBackgroundError()
        if (pendingMirageError != null) deps.chatStatus.accept(pendingMirageError)
        val pendingTsttError: String? = TsttModelDownloader.consumePendingBackgroundError()
        if (pendingTsttError != null) deps.chatStatus.accept(pendingTsttError)
        val pendingTinyVocaError: String? = TinyVocaPackDownloader.consumePendingBackgroundError()
        if (pendingTinyVocaError != null) deps.chatStatus.accept(pendingTinyVocaError)
    }

    fun unbindDownloadUis() {
        CactusWhistleModelDownloader.unbindUi(cactusWhistleDownloadUiCallback)
        CactusMirageModelDownloader.unbindUi(mirageDownloadUiCallback)
        TsttModelDownloader.unbindUi(tsttDownloadUiCallback)
        TinyVocaPackDownloader.unbindUi(tinyVocaDownloadUiCallback)
    }

    fun cactusWhistleDownloadUi(): CactusWhistleModelDownloader.UiCallbacks = cactusWhistleDownloadUiCallback

    fun mirageDownloadUi(): CactusMirageModelDownloader.UiCallbacks = mirageDownloadUiCallback

    fun tinyVocaDownloadUi(): TinyVocaPackDownloader.UiCallbacks = tinyVocaDownloadUiCallback

    fun mount(configuration: LinearLayout, ink: Int, inkMuted: Int) {
        networkToolsBox = IntegrationsSettingsRows.mountToolsCard(
            configuration, host, deps,
        ) { bindingFields }
        val notificationViews = IntegrationsSettingsRows.mountNotificationCard(
            configuration, host, deps, ink,
            isBinding = { bindingFields },
            saveAllowlist = { saveNotificationAllowlist() },
        )
        notificationAccessBox = notificationViews.box
        notificationAllowlistField = notificationViews.field
        calendarStatusText = IntegrationsSettingsRows.mountCalendarCard(
            configuration, host, deps, ink,
        ) { refreshCalendarPickerStatus() }
        val speechViews = IntegrationsSettingsRows.mountSpeechCard(
            configuration, host, deps, ink,
            isBinding = { bindingFields },
            paintSpeech = { paintSpeechInputControls() },
            paintTinyVoca = { paintTinyVocaPackStatus() },
        )
        speechInputOmniButton = speechViews.omniButton
        speechInputWhistleButton = speechViews.whistleButton
        speechInputTsttButton = speechViews.tsttButton
        speechInputCactusContainer = speechViews.cactus.container
        speechInputCactusStatus = speechViews.cactus.status
        speechInputCactusDownloadButton = speechViews.cactus.downloadButton
        speechInputCactusCancelButton = speechViews.cactus.cancelButton
        speechInputCactusPickButton = speechViews.cactus.pickButton
        speechInputCactusClearButton = speechViews.cactus.clearButton
        val mirageViews = IntegrationsSettingsRows.mountVisionCard(
            configuration, host, deps, ink,
            paintMirage = { paintMirageControls() },
        )
        mirageStatus = mirageViews.status
        mirageDownloadButton = mirageViews.downloadButton
        mirageCancelButton = mirageViews.cancelButton
        miragePickButton = mirageViews.pickButton
        mirageClearButton = mirageViews.clearButton
        speechInputTsttContainer = speechViews.tstt.container
        speechInputTsttStatus = speechViews.tstt.status
        speechInputTsttDownloadButton = speechViews.tstt.downloadButton
        speechInputTsttCancelButton = speechViews.tstt.cancelButton
        speechInputTsttPickButton = speechViews.tstt.pickButton
        speechInputTsttClearButton = speechViews.tstt.clearButton
        tinyVocaTtsBox = speechViews.tinyVoca.box
        tinyVocaStatus = speechViews.tinyVoca.status
        tinyVocaDownloadButton = speechViews.tinyVoca.downloadButton
        tinyVocaCancelButton = speechViews.tinyVoca.cancelButton
        tinyVocaRemoveButton = speechViews.tinyVoca.removeButton
    }

    fun syncControls() {
        val networkBox = networkToolsBox ?: return
        val prefs = deps.preferences.get()
        bindingFields = true
        networkBox.isChecked = prefs.networkToolsEnabled()
        notificationAccessBox?.let { it.isChecked = prefs.notificationAccessEnabled() }
        notificationAllowlistField?.let { field ->
            val allowlistText = StringBuilder()
            for (pkg in prefs.notificationAllowlist()) {
                if (allowlistText.isNotEmpty()) allowlistText.append('\n')
                allowlistText.append(pkg)
            }
            field.setText(allowlistText.toString())
        }
        tinyVocaTtsBox?.let { it.isChecked = prefs.tinyVocaEnglishTtsEnabled() }
        paintTinyVocaPackStatus()
        paintSpeechInputControls()
        refreshCalendarPickerStatus()
        bindingFields = false
    }

    fun syncFields() {
        val networkBox = networkToolsBox ?: return
        val prefs = deps.preferences.get()
        bindingFields = true
        networkBox.isChecked = prefs.networkToolsEnabled()
        tinyVocaTtsBox?.let { it.isChecked = prefs.tinyVocaEnglishTtsEnabled() }
        paintTinyVocaPackStatus()
        paintSpeechInputControls()
        bindingFields = false
        refreshCalendarPickerStatus()
    }

    fun refreshCalendarPickerStatus() {
        val statusText = calendarStatusText ?: return
        val prefs = deps.preferences.get()
        val id: String? = prefs.calendarWriteId()
        if (id == null || id.trim { it <= ' ' }.isEmpty()) {
            statusText.text = host.getString(R.string.calendar_none_picked)
            return
        }
        val rawLabel: String? = prefs.calendarWriteLabel()
        val label = if (rawLabel == null || rawLabel.trim { it <= ' ' }.isEmpty()) {
            id.trim { it <= ' ' }
        } else {
            rawLabel.trim { it <= ' ' } + " (id " + id.trim { it <= ' ' } + ")"
        }
        statusText.text = host.getString(R.string.calendar_picked, label)
    }

    fun paintSpeechInputControls() {
        val prefs = deps.preferences.get()
        val mode = prefs.speechInputMode()
        StillwaterUi.segmented(speechInputOmniButton, mode == SpeechInputMode.OMNI_AUDIO)
        StillwaterUi.segmented(speechInputWhistleButton, mode == SpeechInputMode.CACTUS_WHISTLE_STT)
        StillwaterUi.segmented(speechInputTsttButton, mode == SpeechInputMode.TSTT_STT)
        val store = CactusWhistleModelStore(host.settingsActivity())
        var path: String? = prefs.cactusWhistleModelPath()
        var hasPath = path != null && path.trim { it <= ' ' }.isNotEmpty()
        if (hasPath && path != null && !File(path).isFile) {
            prefs.setCactusWhistleModelPath("")
            hasPath = false
        }
        if (!hasPath && store.isReady()) {
            val readyPath = store.modelFile().absolutePath
            path = readyPath
            prefs.setCactusWhistleModelPath(readyPath)
            hasPath = true
        }
        val downloading = CactusWhistleModelDownloader.isDownloading()
        speechInputCactusContainer?.let { container ->
            container.visibility =
                if (mode == SpeechInputMode.CACTUS_WHISTLE_STT || downloading) View.VISIBLE else View.GONE
        }
        speechInputCactusStatus?.let { status ->
            if (downloading) {
                val current: CharSequence? = status.text
                val currentStr = current?.toString() ?: ""
                if (!currentStr.contains("%")) {
                    status.text = host.getString(R.string.model_download_starting)
                }
            } else {
                val availability = CactusWhistleBridge.availability(path)
                val fileName = path?.let { File(it).name } ?: ""
                val label = when {
                    !hasPath -> host.getString(R.string.speech_input_cactus_model_none)
                    availability.available -> {
                        val readyMsg = if (mode == SpeechInputMode.CACTUS_WHISTLE_STT) {
                            host.getString(R.string.speech_input_cactus_status_ready)
                        } else {
                            host.getString(R.string.speech_input_cactus_ready_select_mode)
                        }
                        fileName + " · " + readyMsg
                    }
                    else -> fileName + " · " + availability.message
                }
                status.text = label
            }
        }
        speechInputCactusDownloadButton?.let { it.isEnabled = !downloading && !store.isReady() }
        speechInputCactusCancelButton?.let { button ->
            button.isEnabled = downloading
            button.visibility = if (downloading) View.VISIBLE else View.GONE
        }
        speechInputCactusPickButton?.let { it.isEnabled = !downloading }
        speechInputCactusClearButton?.let { it.isEnabled = !downloading && (hasPath || store.isReady()) }

        paintTsttControls(prefs, mode)
        paintMirageControls()
    }

    fun paintMirageControls() {
        val prefs = deps.preferences.get()
        val store = CactusMirageModelStore(host.settingsActivity())
        var path: String? = prefs.cactusMirageModelPath()
        var hasPath = path != null && path.trim { it <= ' ' }.isNotEmpty()
        if (hasPath && path != null && !File(path).isFile) {
            prefs.setCactusMirageModelPath("")
            hasPath = false
        }
        val storeReady = store.isReady()
        if (!hasPath && storeReady) {
            val readyPath = store.modelFile().absolutePath
            path = readyPath
            prefs.setCactusMirageModelPath(readyPath)
            hasPath = true
        }
        val downloading = CactusMirageModelDownloader.isDownloading()
        val state = MirageSettingsState.compute(
            downloading = downloading,
            hasPath = hasPath,
            storeReady = storeReady,
            runtimeAvailable = CactusMirageBridge.isNativeAvailable(),
        )
        mirageStatus?.let { status ->
            if (downloading) {
                val currentStr: CharSequence? = status.text
                if (currentStr?.contains("%") != true) {
                    status.text = host.getString(R.string.model_download_starting)
                }
            } else {
                val fileName = path?.let { File(it).name } ?: ""
                status.text = when (state.status) {
                    MirageStatusKind.MISSING ->
                        host.getString(R.string.mirage_status_missing)
                    MirageStatusKind.UNAVAILABLE ->
                        if (fileName.isEmpty()) {
                            host.getString(R.string.mirage_status_unavailable)
                        } else {
                            fileName + " · " +
                                host.getString(R.string.mirage_status_unavailable)
                        }
                    MirageStatusKind.READY ->
                        fileName + " · " + host.getString(R.string.mirage_status_ready)
                    MirageStatusKind.DOWNLOADING ->
                        host.getString(R.string.model_download_starting)
                }
            }
        }
        mirageDownloadButton?.let { it.isEnabled = state.downloadEnabled }
        mirageCancelButton?.let { button ->
            button.isEnabled = state.cancelEnabled
            button.visibility = if (state.cancelVisible) View.VISIBLE else View.GONE
        }
        miragePickButton?.let { it.isEnabled = state.pickEnabled }
        mirageClearButton?.let { it.isEnabled = state.clearEnabled }
    }

    private fun paintTsttControls(prefs: RuntimePreferences, mode: SpeechInputMode) {
        val store = TsttModelStore(host.settingsActivity())
        var path: String? = prefs.tsttModelPath()
        var hasPath = path != null && path.trim { it <= ' ' }.isNotEmpty()
        if (hasPath && path != null && !File(path).isFile) {
            prefs.setTsttModelPath("")
            hasPath = false
        }
        val readyManaged: File? = store.readyModelFile()
        if (!hasPath && readyManaged != null) {
            val readyPath = readyManaged.absolutePath
            path = readyPath
            prefs.setTsttModelPath(readyPath)
            hasPath = true
        }
        val downloading = TsttModelDownloader.isDownloading()
        speechInputTsttContainer?.let { container ->
            container.visibility =
                if (mode == SpeechInputMode.TSTT_STT || downloading) View.VISIBLE else View.GONE
        }
        speechInputTsttStatus?.let { status ->
            if (downloading) {
                val current: CharSequence? = status.text
                val currentStr = current?.toString() ?: ""
                if (!currentStr.contains("%")) {
                    status.text = host.getString(R.string.model_download_starting)
                }
            } else {
                val availability = TsttBridge.availability(path)
                val fileName = path?.let { File(it).name } ?: ""
                val label = when {
                    !hasPath -> host.getString(R.string.speech_input_tstt_model_none)
                    availability.available -> {
                        val readyMsg = if (mode == SpeechInputMode.TSTT_STT) {
                            host.getString(R.string.speech_input_tstt_status_ready)
                        } else {
                            host.getString(R.string.speech_input_tstt_ready_select_mode)
                        }
                        fileName + " · " + readyMsg
                    }
                    else -> fileName + " · " + availability.message
                }
                status.text = label
            }
        }
        speechInputTsttDownloadButton?.let { it.isEnabled = !downloading && readyManaged == null }
        speechInputTsttCancelButton?.let { button ->
            button.isEnabled = downloading
            button.visibility = if (downloading) View.VISIBLE else View.GONE
        }
        speechInputTsttPickButton?.let { it.isEnabled = !downloading }
        speechInputTsttClearButton?.let { it.isEnabled = !downloading && (hasPath || readyManaged != null) }
    }

    fun paintTinyVocaPackStatus() {
        val status = tinyVocaStatus ?: return
        val ready = TinyVocaPackStore(host.settingsActivity()).isReady()
        val downloading = TinyVocaPackDownloader.isDownloading()
        if (downloading) {
            val current: CharSequence? = status.text
            val currentStr = current?.toString() ?: ""
            if (!currentStr.contains("%")) {
                status.text = host.getString(R.string.model_download_starting)
            }
        } else if (!ready) {
            status.text = host.getString(R.string.tiny_voca_status_missing)
        } else if (!TinyVocaPhonemizerBridge.isNativeLibraryAvailable()) {
            status.text = host.getString(R.string.tiny_voca_status_no_phonemizer)
        } else if (!deps.preferences.get().tinyVocaEnglishTtsEnabled()) {
            status.text = host.getString(R.string.tiny_voca_status_ready_enable)
        } else {
            status.text = host.getString(R.string.tiny_voca_status_ready)
        }
        tinyVocaDownloadButton?.let { it.isEnabled = !downloading && !ready }
        tinyVocaCancelButton?.let { button ->
            button.isEnabled = downloading
            button.visibility = if (downloading) View.VISIBLE else View.GONE
        }
        tinyVocaRemoveButton?.let { it.isEnabled = !downloading && ready }
    }

    private fun saveNotificationAllowlist() {
        val field = notificationAllowlistField ?: return
        val raw = field.text?.toString() ?: ""
        val packages = LinkedHashSet<String>()
        for (line in raw.split(Regex("[\n,]+"))) {
            val trimmed = line.trim { it <= ' ' }
            if (trimmed.isNotEmpty()) packages.add(trimmed)
        }
        deps.preferences.get().setNotificationAllowlist(packages)
        deps.chatStatus.accept(host.getString(R.string.notification_access_allowlist_saved))
    }
}
