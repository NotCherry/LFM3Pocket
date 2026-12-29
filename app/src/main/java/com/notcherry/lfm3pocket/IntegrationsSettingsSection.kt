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
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.util.LinkedHashSet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import java.util.function.Supplier

internal data class ReconciledPack(
    val prefPath: String?, val resolvedPath: String?, val hasPath: Boolean,
    val storeReady: Boolean, val runtimeAvailable: Boolean = false,
    val availability: SttAvailability? = null,
)

internal fun reconcileVoicePack(
    rawPath: String?, readyPath: String?, writePath: (String) -> Unit,
    checkAvailability: ((String?) -> SttAvailability)? = null, runtimeAvailable: Boolean = false,
): ReconciledPack {
    var path = rawPath
    var hasPath = !rawPath.isNullOrBlank()
    var persisted = rawPath
    if (hasPath && path != null && !File(path).isFile) {
        writePath("")
        persisted = ""
        hasPath = false
    }
    if (!hasPath && readyPath != null) {
        path = readyPath
        writePath(readyPath)
        persisted = readyPath
        hasPath = true
    }
    return ReconciledPack(
        persisted, path, hasPath, readyPath != null, runtimeAvailable, checkAvailability?.invoke(path),
    )
}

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

    @Volatile private var whistleCache: ReconciledPack? = null
    @Volatile private var mirageCache: ReconciledPack? = null
    @Volatile private var tsttCache: ReconciledPack? = null
    @Volatile private var tinyVocaReadyCache: Boolean? = null
    private val reconcileRunning = AtomicBoolean(false)
    private val reconcileDirty = AtomicBoolean(false)

    private inline fun uiIfAlive(crossinline block: () -> Unit) {
        deps.runOnUiThread.accept {
            if (host.isHostFinishing()) return@accept
            block()
        }
    }

    private val cactusWhistleDownloadUiCallback: CactusWhistleModelDownloader.UiCallbacks =
        object : CactusWhistleModelDownloader.UiCallbacks {
            override fun onProgress(name: String, written: Long, total: Long) = uiIfAlive {
                speechInputCactusStatus?.let { status ->
                    val label = CactusWhistleModelDownloader.formatProgressLabel(name, written, total)
                    status.text = host.getString(R.string.speech_input_cactus_downloading, label)
                }
            }
            override fun onDone(modelFile: File) = uiIfAlive {
                deps.preferences.get().setCactusWhistleModelPath(modelFile.absolutePath)
                paintSpeechInputControls()
                deps.updateControls.run()
                deps.chatStatus.accept(host.getString(R.string.speech_input_cactus_status_ready))
            }
            override fun onError(message: String) = uiIfAlive {
                paintSpeechInputControls()
                deps.chatStatus.accept(message)
            }
            override fun onCancelled() = uiIfAlive {
                paintSpeechInputControls()
                deps.chatStatus.accept(host.getString(R.string.model_download_cancelled))
            }
        }

    private val mirageDownloadUiCallback: CactusMirageModelDownloader.UiCallbacks =
        object : CactusMirageModelDownloader.UiCallbacks {
            override fun onProgress(name: String, written: Long, total: Long) = uiIfAlive {
                mirageStatus?.let { status ->
                    val label = CactusMirageModelDownloader.formatProgressLabel(name, written, total)
                    status.text = host.getString(R.string.mirage_downloading, label)
                }
            }
            override fun onDone(modelFile: File) = uiIfAlive {
                deps.preferences.get().setCactusMirageModelPath(modelFile.absolutePath)
                paintMirageControls()
                deps.updateControls.run()
                deps.chatStatus.accept(host.getString(R.string.mirage_status_ready))
            }
            override fun onError(message: String) = uiIfAlive {
                paintMirageControls()
                deps.chatStatus.accept(message)
            }
            override fun onCancelled() = uiIfAlive {
                paintMirageControls()
                deps.chatStatus.accept(host.getString(R.string.model_download_cancelled))
            }
        }

    private val tsttDownloadUiCallback: TsttModelDownloader.UiCallbacks =
        object : TsttModelDownloader.UiCallbacks {
            override fun onProgress(name: String, written: Long, total: Long) = uiIfAlive {
                speechInputTsttStatus?.let { status ->
                    val label = CactusWhistleModelDownloader.formatProgressLabel(name, written, total)
                    status.text = host.getString(R.string.speech_input_cactus_downloading, label)
                }
            }
            override fun onDone(modelFile: File) = uiIfAlive {
                deps.preferences.get().setTsttModelPath(modelFile.absolutePath)
                paintSpeechInputControls()
                deps.updateControls.run()
                deps.chatStatus.accept(host.getString(R.string.speech_input_tstt_status_ready))
            }
            override fun onError(message: String) = uiIfAlive {
                paintSpeechInputControls()
                deps.chatStatus.accept(message)
            }
            override fun onCancelled() = uiIfAlive {
                paintSpeechInputControls()
                deps.chatStatus.accept(host.getString(R.string.model_download_cancelled))
            }
        }

    private val tinyVocaDownloadUiCallback: TinyVocaPackDownloader.UiCallbacks =
        object : TinyVocaPackDownloader.UiCallbacks {
            override fun onProgress(name: String, written: Long, total: Long) = uiIfAlive {
                tinyVocaStatus?.let { status ->
                    val label = CactusWhistleModelDownloader.formatProgressLabel(name, written, total)
                    status.text = host.getString(R.string.tiny_voca_downloading, label)
                }
            }
            override fun onDone() = uiIfAlive {
                paintTinyVocaPackStatus()
                deps.updateControls.run()
                deps.chatStatus.accept(host.getString(R.string.tiny_voca_status_ready))
            }
            override fun onError(message: String) = uiIfAlive {
                paintTinyVocaPackStatus()
                deps.chatStatus.accept(message)
            }
            override fun onCancelled() = uiIfAlive {
                paintTinyVocaPackStatus()
                deps.chatStatus.accept(host.getString(R.string.model_download_cancelled))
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
        CactusWhistleModelDownloader.consumePendingBackgroundError()?.let(deps.chatStatus::accept)
        CactusMirageModelDownloader.consumePendingBackgroundError()?.let(deps.chatStatus::accept)
        TsttModelDownloader.consumePendingBackgroundError()?.let(deps.chatStatus::accept)
        TinyVocaPackDownloader.consumePendingBackgroundError()?.let(deps.chatStatus::accept)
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

    @JvmOverloads
    fun paintSpeechInputControls(requestReconcile: Boolean = true) {
        val prefs = deps.preferences.get()
        val mode = prefs.speechInputMode()
        StillwaterUi.segmented(speechInputOmniButton, mode == SpeechInputMode.OMNI_AUDIO)
        StillwaterUi.segmented(speechInputWhistleButton, mode == SpeechInputMode.CACTUS_WHISTLE_STT)
        StillwaterUi.segmented(speechInputTsttButton, mode == SpeechInputMode.TSTT_STT)
        val rawPath: String? = prefs.cactusWhistleModelPath()
        val cached = whistleCache?.takeIf { it.prefPath == rawPath }
        if (requestReconcile && cached == null) requestPackReconcile()
        val path = cached?.resolvedPath ?: rawPath
        val hasPath = cached?.hasPath ?: (rawPath != null && rawPath.trim { it <= ' ' }.isNotEmpty())
        val storeReady = cached?.storeReady ?: false
        val downloading = CactusWhistleModelDownloader.isDownloading()
        speechInputCactusContainer?.let { container ->
            container.visibility =
                if (mode == SpeechInputMode.CACTUS_WHISTLE_STT || downloading) View.VISIBLE else View.GONE
        }
        speechInputCactusStatus?.let { status ->
            updatePackStatusLabel(
                status, downloading, hasPath, path, cached?.availability,
                R.string.speech_input_cactus_model_none,
                if (mode == SpeechInputMode.CACTUS_WHISTLE_STT) {
                    R.string.speech_input_cactus_status_ready
                } else {
                    R.string.speech_input_cactus_ready_select_mode
                },
            )
        }
        setPackButtons(
            speechInputCactusDownloadButton, speechInputCactusCancelButton,
            speechInputCactusPickButton, speechInputCactusClearButton,
            downloading, hasPath, storeReady,
        )
        paintTsttControls(prefs, mode, requestReconcile)
        paintMirageControls(requestReconcile)
    }

    @JvmOverloads
    fun paintMirageControls(requestReconcile: Boolean = true) {
        val prefs = deps.preferences.get()
        val rawPath: String? = prefs.cactusMirageModelPath()
        val cached = mirageCache?.takeIf { it.prefPath == rawPath }
        if (requestReconcile && cached == null) requestPackReconcile()
        val path = cached?.resolvedPath ?: rawPath
        val hasPath = cached?.hasPath ?: (rawPath != null && rawPath.trim { it <= ' ' }.isNotEmpty())
        val storeReady = cached?.storeReady ?: false
        val runtimeAvailable = cached?.runtimeAvailable ?: false
        val downloading = CactusMirageModelDownloader.isDownloading()
        val state = MirageSettingsState.compute(
            downloading = downloading,
            hasPath = hasPath,
            storeReady = storeReady,
            runtimeAvailable = runtimeAvailable,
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

    private fun paintTsttControls(
        prefs: RuntimePreferences,
        mode: SpeechInputMode,
        requestReconcile: Boolean,
    ) {
        val rawPath: String? = prefs.tsttModelPath()
        val cached = tsttCache?.takeIf { it.prefPath == rawPath }
        if (requestReconcile && cached == null) requestPackReconcile()
        val path = cached?.resolvedPath ?: rawPath
        val hasPath = cached?.hasPath ?: (rawPath != null && rawPath.trim { it <= ' ' }.isNotEmpty())
        val storeReady = cached?.storeReady ?: false
        val downloading = TsttModelDownloader.isDownloading()
        speechInputTsttContainer?.let { container ->
            container.visibility =
                if (mode == SpeechInputMode.TSTT_STT || downloading) View.VISIBLE else View.GONE
        }
        speechInputTsttStatus?.let { status ->
            updatePackStatusLabel(
                status, downloading, hasPath, path, cached?.availability,
                R.string.speech_input_tstt_model_none,
                if (mode == SpeechInputMode.TSTT_STT) {
                    R.string.speech_input_tstt_status_ready
                } else {
                    R.string.speech_input_tstt_ready_select_mode
                },
            )
        }
        setPackButtons(
            speechInputTsttDownloadButton, speechInputTsttCancelButton,
            speechInputTsttPickButton, speechInputTsttClearButton,
            downloading, hasPath, storeReady,
        )
    }

    private fun setPackButtons(
        download: Button?, cancel: Button?, pick: Button?, clear: Button?,
        downloading: Boolean, hasPath: Boolean, storeReady: Boolean,
    ) {
        download?.isEnabled = !downloading && !storeReady
        cancel?.let { button ->
            button.isEnabled = downloading
            button.visibility = if (downloading) View.VISIBLE else View.GONE
        }
        pick?.isEnabled = !downloading
        clear?.isEnabled = !downloading && (hasPath || storeReady)
    }

    private fun updatePackStatusLabel(
        status: TextView, downloading: Boolean, hasPath: Boolean, path: String?,
        availability: SttAvailability?, missingRes: Int, readyRes: Int,
    ) {
        if (downloading) {
            if (status.text?.contains("%") != true) {
                status.text = host.getString(R.string.model_download_starting)
            }
            return
        }
        val fileName = path?.let { File(it).name } ?: ""
        status.text = when {
            !hasPath -> host.getString(missingRes)
            availability == null -> fileName
            availability.available -> "$fileName · ${host.getString(readyRes)}"
            else -> "$fileName · ${availability.message}"
        }
    }

    @JvmOverloads
    fun paintTinyVocaPackStatus(requestReconcile: Boolean = true) {
        val status = tinyVocaStatus ?: return
        val cachedReady = tinyVocaReadyCache
        if (requestReconcile && cachedReady == null) requestPackReconcile()
        val ready = cachedReady ?: false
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
        setPackButtons(
            tinyVocaDownloadButton, tinyVocaCancelButton, null, tinyVocaRemoveButton,
            downloading, ready, ready,
        )
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun requestPackReconcile() {
        if (host.isHostFinishing()) return
        val owner = host.settingsActivity() as? LifecycleOwner ?: return
        reconcileDirty.set(true)
        if (!reconcileRunning.compareAndSet(false, true)) return
        owner.lifecycleScope.launch(Dispatchers.IO) {
            try {
                while (reconcileDirty.getAndSet(false)) {
                    if (host.isHostFinishing()) return@launch
                    reconcilePacksOffMainThread()
                    deps.runOnUiThread.accept {
                        if (host.isHostFinishing()) return@accept
                        paintSpeechInputControls(requestReconcile = false)
                        paintTinyVocaPackStatus(requestReconcile = false)
                    }
                }
            } catch (_: Throwable) {
                // Swallow to prevent OOM/linkage errors from breaking lifecycleScope or UI painting.
            } finally {
                reconcileRunning.set(false)
                if (reconcileDirty.get() && !host.isHostFinishing()) {
                    requestPackReconcile()
                }
            }
        }
    }

    private fun reconcilePacksOffMainThread() {
        val activity = host.settingsActivity()
        val prefs = deps.preferences.get()
        val whistleStore = CactusWhistleModelStore(activity)
        val whistleReady = if (whistleStore.isReady()) whistleStore.modelFile().absolutePath else null
        whistleCache = reconcileVoicePack(
            prefs.cactusWhistleModelPath(), whistleReady, prefs::setCactusWhistleModelPath,
            checkAvailability = CactusWhistleBridge::availability,
        )
        val mirageStore = CactusMirageModelStore(activity)
        val mirageReady = if (mirageStore.isReady()) mirageStore.modelFile().absolutePath else null
        mirageCache = reconcileVoicePack(
            prefs.cactusMirageModelPath(), mirageReady, prefs::setCactusMirageModelPath,
            runtimeAvailable = CactusMirageBridge.isNativeAvailable(),
        )
        val tsttStore = TsttModelStore(activity)
        tsttCache = reconcileVoicePack(
            prefs.tsttModelPath(), tsttStore.readyModelFile()?.absolutePath, prefs::setTsttModelPath,
            checkAvailability = TsttBridge::availability,
        )
        tinyVocaReadyCache = TinyVocaPackStore(activity).isReady()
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
