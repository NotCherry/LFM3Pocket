@file:Suppress(
    "LongParameterList",
    "TooGenericExceptionCaught",
    "SwallowedException",
    "ReturnCount",
    "UseCheckOrError",
)

package com.notcherry.lfm3pocket

import android.widget.Button
import android.widget.EditText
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
        // Build from currentSettings only so toggling a checkbox never silently commits
        // unconfirmed edits in the ctx/threads/tokens inputs. Do not early-return when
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

internal fun parseSettingsField(field: EditText?): Int {
    val text = field?.text?.toString() ?: throw IllegalStateException("Settings fields are not mounted.")
    return text.toInt()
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
