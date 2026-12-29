@file:Suppress(
    "LongMethod",
    "LongParameterList",
    "TooManyFunctions",
    "CyclomaticComplexMethod",
    "TooGenericExceptionCaught",
    "ReturnCount",
    "NestedBlockDepth",
    "ComplexCondition",
    "MagicNumber",
    "SwallowedException",
    "SpreadOperator",
)

package com.notcherry.lfm3pocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.ExecutorService
import java.util.function.BiFunction
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Function
import java.util.function.Predicate
import java.util.function.Supplier

/** Settings scroll section for prompt lookup, Vulkan GPU offload, reasoning, and inline benchmark.
 *  Context/threads/response length are automatic — no limit fields here. */
class InferenceSettingsSection(
    private val host: MainActivitySettingsHost, private val store: InferenceSettingsStore,
    private val currentSettings: Supplier<InferenceSettings>,
    private val onSettingsSaved: Consumer<InferenceSettings>,
    private val configureEngine: Consumer<InferenceSettings>,
    private val settingsLoaded: BooleanSupplier, private val activityBusy: BooleanSupplier,
    private val generating: BooleanSupplier, private val modelHandle: Supplier<Long>,
    private val worker: ExecutorService, private val updateControls: Runnable,
    private val bundledImages: BundledImageSettings,
    private val chatStatus: Consumer<CharSequence>, private val draftHooks: DraftModelHooks?,
) {
    /** Bundled image settings saved together with inference (quiet persist on inference save). */
    interface BundledImageSettings {
        fun readForBundledSave(): ImageSettings
        fun persistBundledQuiet(next: ImageSettings)
    }

    /** Optional speculative draft GGUF controls (DSpark / DFlash / Draft-Simple). */
    interface DraftModelHooks {
        fun onPickDraftModel()
        fun onClearDraftModel()
        fun activeDraftLabel(): String?
    }

    private var benchmarkRunning = false
    fun isBenchmarkRunning(): Boolean = benchmarkRunning
    private var bindingFields = false
    private var promptLookupBox: CheckBox? = null
    private var draftModelStatus: TextView? = null
    private var draftDownloadButton: Button? = null
    private var draftCancelButton: Button? = null
    private var draftPickButton: Button? = null
    private var draftClearButton: Button? = null
    private var draftDownloadController: DraftDownloadUiController? = null
    private var cachedRuntimePrefs: RuntimePreferences? = null
    private var lastPaintedBuildInfoKey: String? = null
    private var selectedGpuBackend: GpuBackend = GpuBackend.OFF
    private var gpuOffButton: Button? = null
    private var gpuVulkanButton: Button? = null
    private var gpuOpenClButton: Button? = null
    private var selectedReasoningLevel: ReasoningLevel = ReasoningLevel.AUTO
    private var reasoningAutoButton: Button? = null
    private var reasoningOffButton: Button? = null
    private var reasoningLowButton: Button? = null
    private var reasoningMediumButton: Button? = null
    private var reasoningHighButton: Button? = null
    private var settingsInlineError: TextView? = null
    private var settingsSavedLabel: TextView? = null
    private var settingsBenchResult: TextView? = null
    private var settingsBuildInfo: TextView? = null
    private var promptLookupToggle: PromptLookupToggle? = null
    private var gpuBackendSelector: GpuBackendSelector? = null

    fun mount(configuration: LinearLayout, ink: Int, inkMuted: Int) {
        val initial = currentSettings.get()
        val vulkanBuilt = safeIsVulkanBuildEnabled()
        val openClBuilt = safeIsOpenClBuildEnabled()
        selectedGpuBackend = normalizeDisplayGpuBackend(initial.gpuBackend, vulkanBuilt, openClBuilt)
        selectedReasoningLevel = initial.reasoningLevel
        val inferenceCard = StillwaterUi.settingsCard(
            configuration, host.getString(R.string.inference_heading),
        )
        StillwaterUi.settingsHelp(
            inferenceCard, host.getString(R.string.inference_automatic_hint),
        )
        StillwaterUi.settingsDivider(inferenceCard)

        val lookupBox = CheckBox(host.settingsActivity())
        promptLookupBox = lookupBox
        lookupBox.id = R.id.settings_prompt_lookup
        lookupBox.setText(R.string.prompt_lookup_label)
        StillwaterUi.styleCheck(lookupBox)
        lookupBox.isChecked = initial.promptLookup
        lookupBox.setOnCheckedChangeListener { _, checked -> savePromptLookupToggle(checked) }
        inferenceCard.addView(lookupBox, LinearLayout.LayoutParams(-1, -2))
        StillwaterUi.settingsHelp(inferenceCard, host.getString(R.string.prompt_lookup_hint))

        draftHooks?.let { hooks ->
            val draftTitle = host.label(host.getString(R.string.draft_model_label), 14, ink)
            draftTitle.typeface = StillwaterUi.sansMedium(host.settingsActivity())
            draftTitle.setPadding(0, host.dp(8), 0, host.dp(2))
            StillwaterReadable.prepareWrappingLabel(draftTitle)
            inferenceCard.addView(draftTitle)

            val status = host.label(formatDraftStatus(), 13, inkMuted)
            draftModelStatus = status
            status.id = R.id.settings_draft_status
            StillwaterReadable.prepareWrappingLabel(status)
            inferenceCard.addView(status)

            val controller = DraftDownloadUiController(
                host = host,
                chatStatus = chatStatus,
                updateControls = updateControls,
                enablePromptLookup = Runnable { enablePromptLookupIfDisabled() },
            ).also { draftDownloadController = it }
            controller.observeLifecycle()

            val downloadButton = host.button(host.getString(R.string.draft_model_download))
            draftDownloadButton = downloadButton
            downloadButton.id = R.id.settings_draft_download
            StillwaterUi.outlined(downloadButton)
            downloadButton.setOnClickListener { controller.onDownloadClicked() }

            val cancelButton = host.button(host.getString(R.string.draft_model_download_cancel))
            draftCancelButton = cancelButton
            cancelButton.id = R.id.settings_draft_cancel
            StillwaterUi.outlined(cancelButton)
            cancelButton.visibility = View.GONE
            cancelButton.setOnClickListener { controller.onCancelClicked() }

            StillwaterReadable.addFlexibleButtonRow(
                inferenceCard, host.settingsActivity(), 48, downloadButton, cancelButton,
            )

            val pickButton = host.button(host.getString(R.string.draft_model_pick))
            draftPickButton = pickButton
            pickButton.id = R.id.settings_draft_pick
            StillwaterUi.outlined(pickButton)
            pickButton.setOnClickListener { hooks.onPickDraftModel() }

            val clearButton = host.button(host.getString(R.string.draft_model_clear))
            draftClearButton = clearButton
            clearButton.id = R.id.settings_draft_clear
            StillwaterUi.outlined(clearButton)
            clearButton.setOnClickListener { hooks.onClearDraftModel() }

            StillwaterReadable.addFlexibleButtonRow(
                inferenceCard, host.settingsActivity(), 48, pickButton, clearButton,
            )
        }
        StillwaterUi.settingsDivider(inferenceCard)

        if (vulkanBuilt || openClBuilt) {
            val gpuTitle = host.label(host.getString(R.string.gpu_offload_label), 16, ink)
            gpuTitle.typeface = StillwaterUi.sansMedium(host.settingsActivity())
            inferenceCard.addView(gpuTitle)
            StillwaterUi.settingsHelp(inferenceCard, host.getString(R.string.gpu_offload_hint))

            val gpuButtons = ArrayList<Button>(3)
            val offButton = gpuBackendChoice(GpuBackend.OFF, R.string.gpu_backend_off, R.id.settings_gpu_off)
            gpuOffButton = offButton
            gpuButtons.add(offButton)
            if (vulkanBuilt) {
                val vulkanButton = gpuBackendChoice(
                    GpuBackend.VULKAN, R.string.gpu_backend_vulkan, R.id.settings_gpu_vulkan,
                )
                gpuVulkanButton = vulkanButton
                gpuButtons.add(vulkanButton)
            } else {
                gpuVulkanButton = null
            }
            if (openClBuilt) {
                val openClButton = gpuBackendChoice(
                    GpuBackend.OPENCL, R.string.gpu_backend_opencl, R.id.settings_gpu_opencl,
                )
                gpuOpenClButton = openClButton
                gpuButtons.add(openClButton)
            } else {
                gpuOpenClButton = null
            }
            val gpuRow = StillwaterReadable.addFlexibleButtonRow(
                inferenceCard, host.settingsActivity(), 48, *gpuButtons.toTypedArray(),
            )
            gpuRow.id = R.id.settings_gpu_offload
            highlightGpuBackend(selectedGpuBackend)
            StillwaterUi.settingsDivider(inferenceCard)
        } else {
            gpuOffButton = null
            gpuVulkanButton = null
            gpuOpenClButton = null
        }

        val reasoningTitle = host.label(host.getString(R.string.reasoning_label), 16, ink)
        reasoningTitle.typeface = StillwaterUi.sansMedium(host.settingsActivity())
        inferenceCard.addView(reasoningTitle)
        StillwaterUi.settingsHelp(inferenceCard, host.getString(R.string.reasoning_hint))

        val autoButton = reasoningChoice(ReasoningLevel.AUTO, R.string.reasoning_auto, R.id.settings_reasoning_auto)
        reasoningAutoButton = autoButton
        val offButton = reasoningChoice(ReasoningLevel.OFF, R.string.reasoning_off, R.id.settings_reasoning_off)
        reasoningOffButton = offButton
        val lowButton = reasoningChoice(ReasoningLevel.LOW, R.string.reasoning_low, R.id.settings_reasoning_low)
        reasoningLowButton = lowButton
        val reasoningRow1 = StillwaterReadable.addFlexibleButtonRow(
            inferenceCard, host.settingsActivity(), 48, autoButton, offButton, lowButton,
        )
        reasoningRow1.id = R.id.settings_reasoning_level

        val mediumButton = reasoningChoice(
            ReasoningLevel.MEDIUM, R.string.reasoning_medium, R.id.settings_reasoning_medium,
        )
        reasoningMediumButton = mediumButton
        val highButton = reasoningChoice(ReasoningLevel.HIGH, R.string.reasoning_high, R.id.settings_reasoning_high)
        reasoningHighButton = highButton
        StillwaterReadable.addFlexibleButtonRow(
            inferenceCard, host.settingsActivity(), 48, mediumButton, highButton,
        )
        highlightReasoning(selectedReasoningLevel)

        val inlineError = host.label("", 14, StillwaterUi.DANGER)
        settingsInlineError = inlineError
        StillwaterReadable.prepareWrappingLabel(inlineError)
        inferenceCard.addView(inlineError)
        val savedLabel = host.label("", 13, StillwaterUi.OK)
        settingsSavedLabel = savedLabel
        savedLabel.id = R.id.settings_saved_confirmation
        StillwaterReadable.prepareWrappingLabel(savedLabel)
        inferenceCard.addView(savedLabel)

        val benchCard = StillwaterUi.settingsCard(configuration, host.getString(R.string.benchmark_heading))
        StillwaterUi.settingsHelp(benchCard, host.getString(R.string.benchmark_help))

        val runBench = host.button(host.getString(R.string.benchmark_run))
        runBench.id = R.id.settings_bench_run
        StillwaterUi.outlined(runBench)
        runBench.setOnClickListener { runInlineBenchmark() }

        val copyBench = host.button(host.getString(R.string.benchmark_copy))
        copyBench.id = R.id.settings_bench_copy
        StillwaterUi.outlined(copyBench)
        copyBench.setOnClickListener { copyBenchmarkResults() }
        StillwaterReadable.addFlexibleButtonRow(benchCard, host.settingsActivity(), 48, runBench, copyBench)

        val benchResult = host.label(host.getString(R.string.benchmark_idle_result), 13, ink)
        settingsBenchResult = benchResult
        benchResult.id = R.id.settings_bench_result
        benchResult.isSingleLine = false
        benchResult.maxLines = 24
        benchResult.setHorizontallyScrolling(false)
        StillwaterUi.styleCodeBlock(benchResult)
        val resParams = LinearLayout.LayoutParams(-1, -2)
        resParams.topMargin = host.dp(12)
        benchCard.addView(benchResult, resParams)

        val buildInfo = host.label(safeNativeBuildInfo(), 12, inkMuted)
        settingsBuildInfo = buildInfo
        buildInfo.id = R.id.settings_build_info
        buildInfo.typeface = StillwaterUi.mono(host.settingsActivity())
        buildInfo.setLineSpacing(0f, 1.3f)
        buildInfo.isSingleLine = false
        buildInfo.maxLines = 16
        buildInfo.setHorizontallyScrolling(false)
        buildInfo.setPadding(0, host.dp(10), 0, 0)
        benchCard.addView(buildInfo)
    }

    fun syncFields() {
        if (!settingsLoaded.getAsBoolean()) return
        val settings = currentSettings.get()
        bindingFields = true
        try {
            promptLookupBox?.isChecked = settings.promptLookup
            selectedGpuBackend = normalizeDisplayGpuBackend(
                settings.gpuBackend, gpuVulkanButton != null, gpuOpenClButton != null,
            )
            highlightGpuBackend(selectedGpuBackend)
            selectedReasoningLevel = settings.reasoningLevel
            highlightReasoning(selectedReasoningLevel)
            draftModelStatus?.text = formatDraftStatus()
            settingsBuildInfo?.text = safeNativeBuildInfo()
        } finally {
            bindingFields = false
        }
    }

    /** Persist [next] (automatic sizing + toggles) with bundled image settings. */
    private fun saveSettings(next: InferenceSettings) {
        settingsInlineError?.text = ""
        val nextImages = bundledImages.readForBundledSave()
        store.save(next, {
            if (host.isHostFinishing()) return@save
            onSettingsSaved.accept(next)
            configureEngine.accept(next)
            bundledImages.persistBundledQuiet(nextImages)
            updateControls.run()
            settingsSavedLabel?.text = host.getString(R.string.settings_saved_confirmation)
        }, { failure ->
            if (host.isHostFinishing()) return@save
            settingsSavedLabel?.text = ""
            settingsInlineError?.text = host.getString(R.string.status_settings_not_saved, failure)
        })
    }

    /** Serialized auto-save controller for boolean InferenceSettings checkboxes (JVM-testable). */
    class BooleanSettingToggle(
        currentSettings: Supplier<InferenceSettings>, readFlag: Predicate<InferenceSettings>,
        applyFlag: BiFunction<InferenceSettings, Boolean, InferenceSettings>,
        activityBusy: BooleanSupplier, settingsLoaded: BooleanSupplier,
        hostFinishing: BooleanSupplier, saveStore: StoreSave,
        setCheckedQuietly: Consumer<Boolean>, onSettingsSaved: Consumer<InferenceSettings>,
        configureEngine: Consumer<InferenceSettings>, updateControls: Runnable,
        chatStatus: Consumer<CharSequence>, inlineError: Consumer<String>,
        settingsNotSavedMessage: Function<String, String>,
    ) {
        fun interface StoreSave {
            fun save(settings: InferenceSettings, onSuccess: Runnable, onFailure: Consumer<String>)
        }

        private val delegate = InferenceBooleanToggle(
            currentSettings, readFlag, applyFlag, activityBusy, settingsLoaded, hostFinishing,
            saveStore, setCheckedQuietly, onSettingsSaved, configureEngine, updateControls,
            chatStatus, inlineError, settingsNotSavedMessage,
        )

        fun onUserToggled(checked: Boolean) {
            delegate.onUserToggled(checked)
        }
    }

    /** JVM-testable state controller for the Prompt lookup auto-save checkbox (JVM-testable). */
    class PromptLookupToggle(
        currentSettings: Supplier<InferenceSettings>, activityBusy: BooleanSupplier,
        settingsLoaded: BooleanSupplier, hostFinishing: BooleanSupplier, saveStore: StoreSave,
        setCheckedQuietly: Consumer<Boolean>, onSettingsSaved: Consumer<InferenceSettings>,
        configureEngine: Consumer<InferenceSettings>, updateControls: Runnable,
        chatStatus: Consumer<CharSequence>, inlineError: Consumer<String>,
        settingsNotSavedMessage: Function<String, String>,
    ) {
        fun interface StoreSave {
            fun save(settings: InferenceSettings, onSuccess: Runnable, onFailure: Consumer<String>)
        }

        private val delegate = InferencePromptLookupToggle(
            currentSettings, activityBusy, settingsLoaded, hostFinishing, saveStore,
            setCheckedQuietly, onSettingsSaved, configureEngine, updateControls, chatStatus, inlineError,
            settingsNotSavedMessage,
        )

        fun onUserToggled(checked: Boolean) {
            delegate.onUserToggled(checked)
        }
    }

    /** Serialized auto-save controller for the GPU backend selector (JVM-testable). */
    class GpuBackendSelector(
        currentSettings: Supplier<InferenceSettings>, activityBusy: BooleanSupplier,
        settingsLoaded: BooleanSupplier, hostFinishing: BooleanSupplier,
        saveStore: BooleanSettingToggle.StoreSave, setSelectionQuietly: Consumer<GpuBackend>,
        onSettingsSaved: Consumer<InferenceSettings>,
        configureEngine: Consumer<InferenceSettings>, updateControls: Runnable,
        chatStatus: Consumer<CharSequence>, inlineError: Consumer<String>,
        settingsNotSavedMessage: Function<String, String>,
    ) {
        private val delegate = InferenceGpuBackendSelector(
            currentSettings, activityBusy, settingsLoaded, hostFinishing, saveStore,
            setSelectionQuietly, onSettingsSaved, configureEngine, updateControls, chatStatus, inlineError,
            settingsNotSavedMessage,
        )

        fun onUserSelected(backend: GpuBackend?) {
            delegate.onUserSelected(backend)
        }
    }

    private fun runtimePrefs(): RuntimePreferences {
        cachedRuntimePrefs?.let { return it }
        val created = RuntimePreferences(host.settingsActivity())
        cachedRuntimePrefs = created
        return created
    }

    fun paintControls(busy: Boolean) {
        val enabled = !busy && settingsLoaded.getAsBoolean()
        promptLookupBox?.isEnabled = enabled
        val rp = runtimePrefs()
        val draftPath = rp.draftModelPath()
        val activeDraft = draftHooks?.activeDraftLabel() ?: ""
        draftDownloadController?.consumePendingResult()
        val downloadingDraft = draftDownloadController?.isDownloading() == true
        draftDownloadButton?.isEnabled = enabled && !downloadingDraft
        draftCancelButton?.visibility = if (downloadingDraft) View.VISIBLE else View.GONE
        draftCancelButton?.isEnabled = downloadingDraft
        draftPickButton?.isEnabled = enabled && !downloadingDraft
        draftClearButton?.isEnabled = enabled && !downloadingDraft && !draftPath.isNullOrEmpty()
        val progressText = draftDownloadController?.formatProgressStatus()
        draftModelStatus?.text = progressText ?: formatDraftStatusText(host, rp, draftPath, activeDraft)
        settingsBuildInfo?.let { buildInfo ->
            val key = draftPath + "|" + activeDraft + "|" + modelHandle.get()
            if (key != lastPaintedBuildInfoKey) {
                lastPaintedBuildInfoKey = key
                buildInfo.text = safeNativeBuildInfo()
            }
        }
        gpuOffButton?.isEnabled = enabled
        gpuVulkanButton?.isEnabled = enabled
        gpuOpenClButton?.isEnabled = enabled
        reasoningAutoButton?.isEnabled = enabled
        reasoningOffButton?.isEnabled = enabled
        reasoningLowButton?.isEnabled = enabled
        reasoningMediumButton?.isEnabled = enabled
        reasoningHighButton?.isEnabled = enabled
    }

    private fun formatDraftStatus(): String {
        val rp = runtimePrefs()
        val active = draftHooks?.activeDraftLabel() ?: ""
        return formatDraftStatusText(host, rp, rp.draftModelPath(), active)
    }

    private fun enablePromptLookupIfDisabled() {
        if (!settingsLoaded.getAsBoolean()) return
        val current = currentSettings.get()
        if (current.promptLookup) return
        setPromptLookupCheckedQuietly(true)
        val next = InferenceSettings(
            current.contextTokens, current.threads, current.maxTokens,
            true, current.reasoningLevel, current.gpuBackend,
        )
        saveSettings(next)
    }

    private fun setPromptLookupCheckedQuietly(checked: Boolean) {
        val lookupBox = promptLookupBox ?: return
        bindingFields = true
        try {
            lookupBox.isChecked = checked
        } finally {
            bindingFields = false
        }
    }

    private fun setGpuBackendQuietly(backend: GpuBackend?) {
        selectedGpuBackend = backend ?: GpuBackend.OFF
        highlightGpuBackend(selectedGpuBackend)
    }

    private fun savePromptLookupToggle(checked: Boolean) {
        if (bindingFields) return
        val toggle = promptLookupToggle ?: PromptLookupToggle(
            currentSettings, activityBusy, settingsLoaded,
            BooleanSupplier { host.isHostFinishing() },
            PromptLookupToggle.StoreSave { settings, onSuccess, onFailure ->
                store.save(settings, onSuccess, onFailure)
            },
            Consumer { value -> setPromptLookupCheckedQuietly(value) },
            onSettingsSaved, configureEngine, updateControls, chatStatus,
            Consumer { message -> settingsInlineError?.text = message ?: "" },
            Function { failure -> host.getString(R.string.status_settings_not_saved, failure) },
        ).also { promptLookupToggle = it }
        toggle.onUserToggled(checked)
    }

    private fun gpuBackendChoice(backend: GpuBackend, labelRes: Int, viewId: Int): Button {
        val choice = host.button(host.getString(labelRes))
        choice.id = viewId
        StillwaterUi.outlined(choice)
        choice.setOnClickListener { selectGpuBackend(backend) }
        return choice
    }

    private fun selectGpuBackend(backend: GpuBackend) {
        if (bindingFields) return
        val selector = gpuBackendSelector ?: GpuBackendSelector(
            currentSettings, activityBusy, settingsLoaded,
            BooleanSupplier { host.isHostFinishing() },
            BooleanSettingToggle.StoreSave { settings, onSuccess, onFailure ->
                store.save(settings, onSuccess, onFailure)
            },
            Consumer { value -> setGpuBackendQuietly(value) },
            onSettingsSaved, configureEngine, updateControls, chatStatus,
            Consumer { message -> settingsInlineError?.text = message ?: "" },
            Function { failure -> host.getString(R.string.status_settings_not_saved, failure) },
        ).also { gpuBackendSelector = it }
        selector.onUserSelected(backend)
    }

    private fun highlightGpuBackend(selected: GpuBackend) {
        highlightGpuButtons(gpuOffButton, gpuVulkanButton, gpuOpenClButton, selected)
    }

    private fun reasoningChoice(level: ReasoningLevel, labelRes: Int, viewId: Int): Button {
        val choice = host.button(host.getString(labelRes))
        choice.id = viewId
        StillwaterUi.outlined(choice)
        choice.setOnClickListener {
            if (activityBusy.getAsBoolean() || !settingsLoaded.getAsBoolean()) return@setOnClickListener
            selectedReasoningLevel = level
            highlightReasoning(level)
            val toSave = readFieldsFromUi()
            saveSettings(toSave)
            chatStatus.accept(toSave.summary())
        }
        return choice
    }

    private fun highlightReasoning(selected: ReasoningLevel) {
        highlightReasoningButtons(
            reasoningAutoButton, reasoningOffButton, reasoningLowButton,
            reasoningMediumButton, reasoningHighButton, selected,
        )
    }

    /** Automatic sizing from current settings; only the toggles come from the UI. */
    private fun readFieldsFromUi(): InferenceSettings {
        val current = currentSettings.get()
        val backend = if (gpuOffButton == null) current.gpuBackend else selectedGpuBackend
        return InferenceSettings(
            current.contextTokens, current.threads, current.maxTokens,
            promptLookupBox?.isChecked ?: current.promptLookup, selectedReasoningLevel, backend,
        )
    }

    private fun runInlineBenchmark() {
        if (host.isHostFinishing() || benchmarkRunning || activityBusy.getAsBoolean() ||
            generating.getAsBoolean()
        ) {
            return
        }
        val handle = modelHandle.get()
        if (handle == 0L) {
            settingsBenchResult?.text = host.getString(R.string.benchmark_need_model)
            return
        }
        val limits = if (settingsLoaded.getAsBoolean()) readFieldsFromUi() else currentSettings.get()
        val benchLimits = limits
        benchmarkRunning = true
        settingsBenchResult?.text = host.getString(R.string.benchmark_running)
        updateControls.run()
        worker.execute {
            var report: String?
            try {
                report = NativeBridge.runBenchmark(handle, benchLimits)
            } catch (e: Throwable) {
                report = "Benchmark failed: " + (e.message ?: e.javaClass.simpleName)
            }
            val text = report ?: "Benchmark returned no result."
            host.settingsMainHandler().post {
                benchmarkRunning = false
                if (host.isHostFinishing()) return@post
                settingsBenchResult?.text = text
                updateControls.run()
            }
        }
    }

    private fun copyBenchmarkResults() {
        val benchResult = settingsBenchResult ?: return
        val text = benchResult.text
        if (text.isNullOrEmpty()) return
        val context = host.settingsActivity()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("Hanami benchmark", text))
        chatStatus.accept(host.getString(R.string.benchmark_copied))
    }

    companion object {

        @JvmStatic
        fun normalizeDisplayGpuBackend(
            persisted: GpuBackend?,
            vulkanAvailable: Boolean,
            openClAvailable: Boolean,
        ): GpuBackend {
            if (persisted == GpuBackend.VULKAN && vulkanAvailable) return GpuBackend.VULKAN
            if (persisted == GpuBackend.OPENCL && openClAvailable) return GpuBackend.OPENCL
            return GpuBackend.OFF
        }
    }
}
