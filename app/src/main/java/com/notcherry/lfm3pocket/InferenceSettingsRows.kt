@file:Suppress(
    "LongParameterList",
    "TooGenericExceptionCaught",
    "SwallowedException",
    "ReturnCount",
    "UseCheckOrError",
)

package com.notcherry.lfm3pocket

import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Context
import android.widget.Button
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.io.File
import java.util.function.BiFunction
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Function
import java.util.function.Predicate
import java.util.function.Supplier

/** Serialized auto-save controller for boolean InferenceSettings checkboxes (JVM-testable). */
internal class InferenceBooleanToggle(
    private val currentSettings: Supplier<InferenceSettings>,
    private val readFlag: Predicate<InferenceSettings>,
    private val applyFlag: BiFunction<InferenceSettings, Boolean, InferenceSettings>,
    private val activityBusy: BooleanSupplier,
    private val settingsLoaded: BooleanSupplier,
    private val hostFinishing: BooleanSupplier,
    private val saveStore: InferenceSettingsSection.BooleanSettingToggle.StoreSave,
    private val setCheckedQuietly: Consumer<Boolean>,
    private val onSettingsSaved: Consumer<InferenceSettings>,
    private val configureEngine: Consumer<InferenceSettings>,
    private val updateControls: Runnable,
    private val chatStatus: Consumer<CharSequence>,
    private val inlineError: Consumer<String>,
    private val settingsNotSavedMessage: Function<String, String>,
) {
    private var saveSeq = 0L

    fun onUserToggled(checked: Boolean) {
        if (activityBusy.getAsBoolean() || !settingsLoaded.getAsBoolean()) {
            setCheckedQuietly.accept(readFlag.test(currentSettings.get()))
            return
        }
        inlineError.accept("")
        // Build from currentSettings (automatic sizing) only. Do not early-return when
        // readFlag(current) == checked because an earlier async save may still be in
        // flight (rapid off->on->off); DataStore serializes edits so the last save wins.
        val current = currentSettings.get()
        val toSave = applyFlag.apply(current, checked)
        val seq = ++saveSeq
        saveStore.save(toSave, {
            if (hostFinishing.getAsBoolean()) return@save
            onSettingsSaved.accept(toSave)
            configureEngine.accept(toSave)
            updateControls.run()
            if (seq == saveSeq) {
                chatStatus.accept(toSave.summary())
            }
        }, { failure ->
            if (hostFinishing.getAsBoolean()) return@save
            if (seq == saveSeq) {
                setCheckedQuietly.accept(readFlag.test(currentSettings.get()))
                inlineError.accept(settingsNotSavedMessage.apply(failure))
            }
        })
    }
}

/** State controller for the Prompt lookup auto-save checkbox (JVM-testable). */
internal class InferencePromptLookupToggle(
    currentSettings: Supplier<InferenceSettings>,
    activityBusy: BooleanSupplier,
    settingsLoaded: BooleanSupplier,
    hostFinishing: BooleanSupplier,
    saveStore: InferenceSettingsSection.PromptLookupToggle.StoreSave,
    setCheckedQuietly: Consumer<Boolean>,
    onSettingsSaved: Consumer<InferenceSettings>,
    configureEngine: Consumer<InferenceSettings>,
    updateControls: Runnable,
    chatStatus: Consumer<CharSequence>,
    inlineError: Consumer<String>,
    settingsNotSavedMessage: Function<String, String>,
) {
    private val delegate = InferenceBooleanToggle(
        currentSettings,
        Predicate { s -> s.promptLookup },
        BiFunction { current, checked ->
            InferenceSettings(
                current.contextTokens, current.threads, current.maxTokens,
                checked, current.reasoningLevel, current.gpuBackend,
            )
        },
        activityBusy, settingsLoaded, hostFinishing,
        InferenceSettingsSection.BooleanSettingToggle.StoreSave { settings, onSuccess, onFailure ->
            saveStore.save(settings, onSuccess, onFailure)
        },
        setCheckedQuietly, onSettingsSaved, configureEngine, updateControls, chatStatus, inlineError,
        settingsNotSavedMessage,
    )

    fun onUserToggled(checked: Boolean) {
        delegate.onUserToggled(checked)
    }
}

/** Serialized auto-save controller for the GPU backend selector (JVM-testable). */
internal class InferenceGpuBackendSelector(
    private val currentSettings: Supplier<InferenceSettings>,
    private val activityBusy: BooleanSupplier,
    private val settingsLoaded: BooleanSupplier,
    private val hostFinishing: BooleanSupplier,
    private val saveStore: InferenceSettingsSection.BooleanSettingToggle.StoreSave,
    private val setSelectionQuietly: Consumer<GpuBackend>,
    private val onSettingsSaved: Consumer<InferenceSettings>,
    private val configureEngine: Consumer<InferenceSettings>,
    private val updateControls: Runnable,
    private val chatStatus: Consumer<CharSequence>,
    private val inlineError: Consumer<String>,
    private val settingsNotSavedMessage: Function<String, String>,
) {
    private var saveSeq = 0L

    fun onUserSelected(backend: GpuBackend?) {
        val chosen = backend ?: GpuBackend.OFF
        if (activityBusy.getAsBoolean() || !settingsLoaded.getAsBoolean()) {
            setSelectionQuietly.accept(currentSettings.get().gpuBackend)
            return
        }
        inlineError.accept("")
        setSelectionQuietly.accept(chosen)
        val current = currentSettings.get()
        val toSave = InferenceSettings(
            current.contextTokens, current.threads, current.maxTokens,
            current.promptLookup, current.reasoningLevel, chosen,
        )
        val seq = ++saveSeq
        saveStore.save(toSave, {
            if (hostFinishing.getAsBoolean()) return@save
            onSettingsSaved.accept(toSave)
            configureEngine.accept(toSave)
            updateControls.run()
            if (seq == saveSeq) {
                chatStatus.accept(toSave.summary())
            }
        }, { failure ->
            if (hostFinishing.getAsBoolean()) return@save
            if (seq == saveSeq) {
                setSelectionQuietly.accept(currentSettings.get().gpuBackend)
                inlineError.accept(settingsNotSavedMessage.apply(failure))
            }
        })
    }
}

internal fun formatDraftStatusText(
    host: MainActivitySettingsHost,
    rp: RuntimePreferences,
    path: String?,
    active: String?,
): String {
    if (path == null || path.isEmpty()) {
        return host.getString(R.string.draft_model_none)
    }
    var name: String? = rp.draftModelName()
    if (name.isNullOrEmpty()) {
        name = File(path).name
    }
    if (!active.isNullOrEmpty()) {
        return "$name ($active)"
    }
    return name ?: ""
}


internal fun highlightGpuButtons(
    offButton: Button?,
    vulkanButton: Button?,
    openClButton: Button?,
    selected: GpuBackend,
) {
    offButton?.let { StillwaterUi.segmented(it, selected == GpuBackend.OFF) }
    vulkanButton?.let { StillwaterUi.segmented(it, selected == GpuBackend.VULKAN) }
    openClButton?.let { StillwaterUi.segmented(it, selected == GpuBackend.OPENCL) }
}

internal fun highlightReasoningButtons(
    autoButton: Button?,
    offButton: Button?,
    lowButton: Button?,
    mediumButton: Button?,
    highButton: Button?,
    selected: ReasoningLevel,
) {
    val auto = autoButton ?: return
    StillwaterUi.segmented(auto, selected == ReasoningLevel.AUTO)
    offButton?.let { StillwaterUi.segmented(it, selected == ReasoningLevel.OFF) }
    lowButton?.let { StillwaterUi.segmented(it, selected == ReasoningLevel.LOW) }
    mediumButton?.let { StillwaterUi.segmented(it, selected == ReasoningLevel.MEDIUM) }
    highButton?.let { StillwaterUi.segmented(it, selected == ReasoningLevel.HIGH) }
}

internal fun safeNativeBuildInfo(): String {
    try {
        return NativeBridge.nativeBuildInfo()
    } catch (ignored: UnsatisfiedLinkError) {
        return "Native build info unavailable until the library loads."
    } catch (ignored: Exception) {
        return "Native build info unavailable until the library loads."
    }
}

internal fun safeIsVulkanBuildEnabled(): Boolean {
    try {
        return NativeBridge.isVulkanBuildEnabled()
    } catch (ignored: UnsatisfiedLinkError) {
        return false
    } catch (ignored: Exception) {
        return false
    }
}

internal fun safeIsOpenClBuildEnabled(): Boolean {
    try {
        return NativeBridge.isOpenClBuildEnabled()
    } catch (ignored: UnsatisfiedLinkError) {
        return false
    } catch (ignored: Exception) {
        return false
    }
}

/**
 * Curated `lfm3-drafters` download picker, RAM guard, metered/space dialogs,
 * and reactive state observer for the Draft Model block in [InferenceSettingsSection].
 */
internal class DraftDownloadUiController(
    private val host: MainActivitySettingsHost,
    private val chatStatus: Consumer<CharSequence>,
    private val updateControls: Runnable,
    private val enablePromptLookup: Runnable,
) {
    fun observeLifecycle() {
        val owner = host.settingsActivity() as? LifecycleOwner ?: return
        // Dispatch on non-immediate Main + drop initial StateFlow replay so mount() inside
        // MainActivityUiBuilder.buildUi() never invokes updateControls() before views finish building.
        owner.lifecycleScope.launch(Dispatchers.Main) {
            DraftModelDownloadTask.state.drop(1).collect {
                if (host.isHostFinishing()) return@collect
                consumePendingResult()
                updateControls.run()
            }
        }
    }

    fun isDownloading(): Boolean = DraftModelDownloadTask.isDownloading()

    fun onDownloadClicked() {
        if (isLowRamDevice(host.settingsActivity())) {
            showLowRamWarning()
        } else {
            showPresetPicker()
        }
    }

    fun onCancelClicked() {
        ModelDownloadManager.getInstance(host.settingsActivity()).cancel(ModelDownloadKind.DRAFT_MODEL)
        updateControls.run()
    }

    fun consumePendingResult() {
        val completedFile = DraftModelDownloadTask.consumeCompletedFile()
        if (completedFile != null) {
            enablePromptLookup.run()
            val name = RuntimePreferences(host.settingsActivity())
                .draftModelName()
                .ifEmpty { completedFile.name }
            chatStatus.accept(host.getString(R.string.draft_model_download_ready, name))
        }
        val error = DraftModelDownloadTask.consumeError()
        if (error != null) {
            chatStatus.accept(host.getString(R.string.draft_model_download_failed, error))
        }
    }

    fun formatProgressStatus(): String? {
        if (!isDownloading()) return null
        val state = DraftModelDownloadTask.state.value
        return if (state is DraftDownloadState.Downloading) {
            host.getString(
                R.string.draft_model_downloading_progress,
                state.displayName,
                ModelDownloadDialogs.formatMb(state.writtenBytes),
                ModelDownloadDialogs.formatMb(state.totalBytes),
            )
        } else {
            host.getString(R.string.draft_model_downloading_starting)
        }
    }

    private fun showLowRamWarning() {
        StillwaterUi.showDialog(
            AlertDialog.Builder(host.settingsActivity())
                .setTitle(R.string.draft_model_low_ram_title)
                .setMessage(R.string.draft_model_low_ram_message)
                .setPositiveButton(R.string.draft_model_low_ram_continue) { _, _ ->
                    showPresetPicker()
                }
                .setNegativeButton(R.string.cancel, null),
        )
    }

    private fun showPresetPicker() {
        val recommended = resolveRecommendedPreset(host.settingsActivity())
        val presets = DraftModelManifest.Preset.entries
        val badge = host.getString(R.string.draft_model_recommended_badge)
        val labels = presets.map { preset ->
            val size = ModelDownloadDialogs.formatMb(preset.expectedBytes)
            if (preset == recommended) {
                "${preset.displayName} · $size · $badge"
            } else {
                "${preset.displayName} · $size"
            }
        }.toTypedArray<CharSequence>()
        StillwaterUi.showDialog(
            AlertDialog.Builder(host.settingsActivity())
                .setTitle(R.string.draft_model_choose_title)
                .setItems(labels) { _, which ->
                    startPresetDownload(presets[which], meteredConfirmed = false)
                }
                .setNegativeButton(R.string.cancel, null),
        )
    }

    private fun startPresetDownload(
        preset: DraftModelManifest.Preset,
        meteredConfirmed: Boolean,
    ) {
        val activity = host.settingsActivity()
        val manager = ModelDownloadManager.getInstance(activity)
        val outcome = manager.startDraftModel(preset, meteredConfirmed)
        if (outcome == ModelDownloadManager.StartResult.METERED_NEEDS_CONFIRMATION) {
            StillwaterUi.showDialog(
                AlertDialog.Builder(activity)
                    .setTitle(R.string.model_download_metered_title)
                    .setMessage(R.string.model_download_metered_message)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        startPresetDownload(preset, meteredConfirmed = true)
                    }
                    .setNegativeButton(R.string.cancel, null),
            )
            return
        }
        handleStartOutcome(outcome, manager)
    }

    private fun handleStartOutcome(
        outcome: ModelDownloadManager.StartResult,
        manager: ModelDownloadManager,
    ) {
        when (outcome) {
            ModelDownloadManager.StartResult.INSUFFICIENT_SPACE -> chatStatus.accept(
                host.getString(
                    R.string.model_download_insufficient_space,
                    ModelDownloadDialogs.formatMb(
                        manager.insufficientSpaceRequiredBytes(ModelDownloadKind.DRAFT_MODEL),
                    ),
                    ModelDownloadDialogs.formatMb(manager.insufficientSpaceUsableBytes()),
                ),
            )
            ModelDownloadManager.StartResult.ALREADY_RUNNING -> chatStatus.accept(
                host.getString(R.string.model_download_already_running),
            )
            ModelDownloadManager.StartResult.SCHEDULE_FAILED -> chatStatus.accept(
                host.getString(R.string.model_download_schedule_failed),
            )
            ModelDownloadManager.StartResult.STARTED -> updateControls.run()
            ModelDownloadManager.StartResult.METERED_NEEDS_CONFIRMATION -> Unit
        }
    }

}

private const val MIN_RECOMMENDED_RAM_BYTES = 6L * 1024L * 1024L * 1024L

private fun isLowRamDevice(context: Context): Boolean {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
    val info = ActivityManager.MemoryInfo()
    am.getMemoryInfo(info)
    return info.totalMem in 1L until MIN_RECOMMENDED_RAM_BYTES
}

private fun resolveRecommendedPreset(context: Context): DraftModelManifest.Preset {
    val runtime = (context.applicationContext as? Lfm3PocketApplication)?.existingRuntime()
    if (runtime != null && runtime.loadedModelName().isNotEmpty()) {
        return DraftModelManifest.recommendForLoadedModel(
            modelName = runtime.loadedModelName(),
            hasVisionProjector = runtime.loadedProjectorKey().isNotEmpty(),
        )
    }
    val snap = ModelLibraryStore(RuntimePreferences(context).raw()).snapshot()
    val defaultModel = snap.defaultModel()
    val hasProjector = defaultModel != null && snap.resolveEffectiveProjector(defaultModel) != null
    return DraftModelManifest.recommendForLoadedModel(defaultModel?.displayName, hasProjector)
}
