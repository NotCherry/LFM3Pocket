package com.notcherry.lfm3pocket;

import android.content.Context;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Settings scroll section for inference limits, prompt lookup, Vulkan GPU offload, and inline benchmark. */
final class InferenceSettingsSection {
    /** Bundled image settings saved together with inference (quiet persist on inference save). */
    interface BundledImageSettings {
        ImageSettings readForBundledSave();

        void persistBundledQuiet(ImageSettings next);
    }

    /** Optional speculative draft GGUF controls (DSpark / DFlash / Draft-Simple). */
    interface DraftModelHooks {
        void onPickDraftModel();
        void onClearDraftModel();
        String activeDraftLabel();
    }

    private final MainActivitySettingsHost host;
    private final InferenceSettingsStore store;
    private final Supplier<InferenceSettings> currentSettings;
    private final Consumer<InferenceSettings> onSettingsSaved;
    private final Consumer<InferenceSettings> configureEngine;
    private final BooleanSupplier settingsLoaded;
    private final BooleanSupplier activityBusy;
    private final BooleanSupplier generating;
    private final Supplier<Long> modelHandle;
    private final ExecutorService worker;
    private final Runnable updateControls;
    private final BundledImageSettings bundledImages;
    private final Consumer<CharSequence> chatStatus;
    private final DraftModelHooks draftHooks;
    private boolean benchmarkRunning;
    private boolean bindingFields;
    private EditText settingsContextField;
    private EditText settingsThreadsField;
    private EditText settingsTokensField;
    private CheckBox promptLookupBox;
    private TextView draftModelStatus;
    private Button draftPickButton;
    private Button draftClearButton;
    private RuntimePreferences cachedRuntimePrefs;
    private String lastPaintedBuildInfoKey;
    private GpuBackend selectedGpuBackend = GpuBackend.OFF;
    private Button gpuOffButton;
    private Button gpuVulkanButton;
    private Button gpuOpenClButton;
    private ReasoningLevel selectedReasoningLevel = ReasoningLevel.AUTO;
    private Button reasoningAutoButton;
    private Button reasoningOffButton;
    private Button reasoningLowButton;
    private Button reasoningMediumButton;
    private Button reasoningHighButton;
    private TextView settingsInlineError;
    private TextView settingsBenchResult;
    private TextView settingsBuildInfo;

    InferenceSettingsSection(MainActivitySettingsHost host, InferenceSettingsStore store,
            Supplier<InferenceSettings> currentSettings, Consumer<InferenceSettings> onSettingsSaved,
            Consumer<InferenceSettings> configureEngine, BooleanSupplier settingsLoaded,
            BooleanSupplier activityBusy, BooleanSupplier generating, Supplier<Long> modelHandle,
            ExecutorService worker, Runnable updateControls, BundledImageSettings bundledImages,
            Consumer<CharSequence> chatStatus, DraftModelHooks draftHooks) {
        this.host = host;
        this.store = store;
        this.currentSettings = currentSettings;
        this.onSettingsSaved = onSettingsSaved;
        this.configureEngine = configureEngine;
        this.settingsLoaded = settingsLoaded;
        this.activityBusy = activityBusy;
        this.generating = generating;
        this.modelHandle = modelHandle;
        this.worker = worker;
        this.updateControls = updateControls;
        this.bundledImages = bundledImages;
        this.chatStatus = chatStatus;
        this.draftHooks = draftHooks;
    }

    void mount(LinearLayout configuration, int ink, int inkMuted) {
        InferenceSettings initial = currentSettings.get();
        boolean vulkanBuilt = safeIsVulkanBuildEnabled();
        boolean openClBuilt = safeIsOpenClBuildEnabled();
        selectedGpuBackend = normalizeDisplayGpuBackend(initial.gpuBackend, vulkanBuilt, openClBuilt);
        selectedReasoningLevel = initial.reasoningLevel;
        LinearLayout inferenceCard = StillwaterUi.settingsCard(configuration,
                host.getString(R.string.inference_heading));
        settingsContextField = host.addSettingInput(inferenceCard, host.getString(R.string.context_label),
                host.getString(R.string.context_hint),
                initial.contextTokens, R.id.settings_context,
                InferenceSettings.CONTEXT_STEP_TOKENS, InferenceSettings.MIN_CONTEXT_TOKENS,
                InferenceSettings.MAX_CONTEXT_TOKENS);
        settingsThreadsField = host.addSettingInput(inferenceCard, host.getString(R.string.decode_threads_label),
                host.getString(R.string.decode_threads_hint),
                initial.threads, R.id.settings_threads, 1, 1, 8);
        settingsTokensField = host.addSettingInput(inferenceCard, host.getString(R.string.response_tokens_label),
                host.getString(R.string.response_tokens_hint),
                initial.maxTokens, R.id.settings_tokens, 1, 1, 2048);

        StillwaterUi.settingsDivider(inferenceCard);

        promptLookupBox = new CheckBox(host.settingsActivity());
        promptLookupBox.setId(R.id.settings_prompt_lookup);
        promptLookupBox.setText(R.string.prompt_lookup_label);
        StillwaterUi.styleCheck(promptLookupBox);
        promptLookupBox.setChecked(initial.promptLookup);
        promptLookupBox.setOnCheckedChangeListener((button, checked) -> savePromptLookupToggle(checked));
        inferenceCard.addView(promptLookupBox, new LinearLayout.LayoutParams(-1, -2));
        StillwaterUi.settingsHelp(inferenceCard, host.getString(R.string.prompt_lookup_hint));

        if (draftHooks != null) {
            TextView draftTitle = host.label(host.getString(R.string.draft_model_label), 14, ink);
            draftTitle.setTypeface(StillwaterUi.sansMedium(host.settingsActivity()));
            draftTitle.setPadding(0, host.dp(8), 0, host.dp(2));
            StillwaterReadable.prepareWrappingLabel(draftTitle);
            inferenceCard.addView(draftTitle);

            draftModelStatus = host.label(formatDraftStatus(), 13, inkMuted);
            draftModelStatus.setId(R.id.settings_draft_status);
            StillwaterReadable.prepareWrappingLabel(draftModelStatus);
            inferenceCard.addView(draftModelStatus);

            draftPickButton = host.button(host.getString(R.string.draft_model_pick));
            draftPickButton.setId(R.id.settings_draft_pick);
            StillwaterUi.outlined(draftPickButton);
            draftPickButton.setOnClickListener(v -> draftHooks.onPickDraftModel());

            draftClearButton = host.button(host.getString(R.string.draft_model_clear));
            draftClearButton.setId(R.id.settings_draft_clear);
            StillwaterUi.outlined(draftClearButton);
            draftClearButton.setOnClickListener(v -> draftHooks.onClearDraftModel());

            StillwaterReadable.addFlexibleButtonRow(inferenceCard, host.settingsActivity(), 48,
                    draftPickButton, draftClearButton);
        }

        StillwaterUi.settingsDivider(inferenceCard);

        if (vulkanBuilt || openClBuilt) {
            TextView gpuTitle = host.label(host.getString(R.string.gpu_offload_label), 16, ink);
            gpuTitle.setTypeface(StillwaterUi.sansMedium(host.settingsActivity()));
            inferenceCard.addView(gpuTitle);
            StillwaterUi.settingsHelp(inferenceCard, host.getString(R.string.gpu_offload_hint));

            java.util.List<Button> gpuButtons = new java.util.ArrayList<>(3);
            gpuOffButton = gpuBackendChoice(GpuBackend.OFF, R.string.gpu_backend_off, R.id.settings_gpu_off);
            gpuButtons.add(gpuOffButton);
            if (vulkanBuilt) {
                gpuVulkanButton = gpuBackendChoice(
                        GpuBackend.VULKAN, R.string.gpu_backend_vulkan, R.id.settings_gpu_vulkan);
                gpuButtons.add(gpuVulkanButton);
            } else {
                gpuVulkanButton = null;
            }
            if (openClBuilt) {
                gpuOpenClButton = gpuBackendChoice(
                        GpuBackend.OPENCL, R.string.gpu_backend_opencl, R.id.settings_gpu_opencl);
                gpuButtons.add(gpuOpenClButton);
            } else {
                gpuOpenClButton = null;
            }
            LinearLayout gpuRow = StillwaterReadable.addFlexibleButtonRow(
                    inferenceCard, host.settingsActivity(), 48,
                    gpuButtons.toArray(new Button[0]));
            gpuRow.setId(R.id.settings_gpu_offload);
            highlightGpuBackend(selectedGpuBackend);

            StillwaterUi.settingsDivider(inferenceCard);
        } else {
            gpuOffButton = null;
            gpuVulkanButton = null;
            gpuOpenClButton = null;
        }

        TextView reasoningTitle = host.label(host.getString(R.string.reasoning_label), 16, ink);
        reasoningTitle.setTypeface(StillwaterUi.sansMedium(host.settingsActivity()));
        inferenceCard.addView(reasoningTitle);
        StillwaterUi.settingsHelp(inferenceCard, host.getString(R.string.reasoning_hint));

        reasoningAutoButton = reasoningChoice(ReasoningLevel.AUTO, R.string.reasoning_auto, R.id.settings_reasoning_auto);
        reasoningOffButton = reasoningChoice(ReasoningLevel.OFF, R.string.reasoning_off, R.id.settings_reasoning_off);
        reasoningLowButton = reasoningChoice(ReasoningLevel.LOW, R.string.reasoning_low, R.id.settings_reasoning_low);
        LinearLayout reasoningRow1 = StillwaterReadable.addFlexibleButtonRow(
                inferenceCard, host.settingsActivity(), 48,
                reasoningAutoButton, reasoningOffButton, reasoningLowButton);
        reasoningRow1.setId(R.id.settings_reasoning_level);

        reasoningMediumButton = reasoningChoice(ReasoningLevel.MEDIUM, R.string.reasoning_medium, R.id.settings_reasoning_medium);
        reasoningHighButton = reasoningChoice(ReasoningLevel.HIGH, R.string.reasoning_high, R.id.settings_reasoning_high);
        StillwaterReadable.addFlexibleButtonRow(
                inferenceCard, host.settingsActivity(), 48,
                reasoningMediumButton, reasoningHighButton);
        highlightReasoning(selectedReasoningLevel);

        settingsInlineError = host.label("", 14, StillwaterUi.DANGER);
        StillwaterReadable.prepareWrappingLabel(settingsInlineError);
        inferenceCard.addView(settingsInlineError);

        LinearLayout benchCard = StillwaterUi.settingsCard(configuration,
                host.getString(R.string.benchmark_heading));
        StillwaterUi.settingsHelp(benchCard, host.getString(R.string.benchmark_help));

        Button runBench = host.button(host.getString(R.string.benchmark_run));
        runBench.setId(R.id.settings_bench_run);
        StillwaterUi.outlined(runBench);
        runBench.setOnClickListener(v -> runInlineBenchmark());

        Button copyBench = host.button(host.getString(R.string.benchmark_copy));
        copyBench.setId(R.id.settings_bench_copy);
        StillwaterUi.outlined(copyBench);
        copyBench.setOnClickListener(v -> copyBenchmarkResults());
        StillwaterReadable.addFlexibleButtonRow(benchCard, host.settingsActivity(), 48,
                runBench, copyBench);

        settingsBenchResult = host.label(host.getString(R.string.benchmark_idle_result), 13, ink);
        settingsBenchResult.setId(R.id.settings_bench_result);
        settingsBenchResult.setSingleLine(false);
        settingsBenchResult.setMaxLines(24);
        settingsBenchResult.setHorizontallyScrolling(false);
        StillwaterUi.styleCodeBlock(settingsBenchResult);
        LinearLayout.LayoutParams resParams = new LinearLayout.LayoutParams(-1, -2);
        resParams.topMargin = host.dp(12);
        benchCard.addView(settingsBenchResult, resParams);

        settingsBuildInfo = host.label(safeNativeBuildInfo(), 12, inkMuted);
        settingsBuildInfo.setId(R.id.settings_build_info);
        settingsBuildInfo.setTypeface(StillwaterUi.mono(host.settingsActivity()));
        settingsBuildInfo.setLineSpacing(0f, 1.3f);
        settingsBuildInfo.setSingleLine(false);
        settingsBuildInfo.setMaxLines(16);
        settingsBuildInfo.setHorizontallyScrolling(false);
        settingsBuildInfo.setPadding(0, host.dp(10), 0, 0);
        benchCard.addView(settingsBuildInfo);
    }

    void syncFields() {
        if (settingsContextField == null || !settingsLoaded.getAsBoolean()) return;
        InferenceSettings settings = currentSettings.get();
        bindingFields = true;
        try {
            settingsContextField.setText(Integer.toString(settings.contextTokens));
            settingsThreadsField.setText(Integer.toString(settings.threads));
            settingsTokensField.setText(Integer.toString(settings.maxTokens));
            if (promptLookupBox != null) promptLookupBox.setChecked(settings.promptLookup);
            selectedGpuBackend = normalizeDisplayGpuBackend(
                    settings.gpuBackend, gpuVulkanButton != null, gpuOpenClButton != null);
            highlightGpuBackend(selectedGpuBackend);
            selectedReasoningLevel = settings.reasoningLevel;
            highlightReasoning(selectedReasoningLevel);
            if (draftModelStatus != null) draftModelStatus.setText(formatDraftStatus());
            if (settingsBuildInfo != null) settingsBuildInfo.setText(safeNativeBuildInfo());
        } finally {
            bindingFields = false;
        }
    }

    static GpuBackend normalizeDisplayGpuBackend(
            GpuBackend persisted, boolean vulkanAvailable, boolean openClAvailable) {
        if (persisted == GpuBackend.VULKAN && vulkanAvailable) return GpuBackend.VULKAN;
        if (persisted == GpuBackend.OPENCL && openClAvailable) return GpuBackend.OPENCL;
        return GpuBackend.OFF;
    }

    void focusContextField() {
        if (settingsContextField != null) settingsContextField.requestFocus();
    }

    void saveInline() {
        if (activityBusy.getAsBoolean() || !settingsLoaded.getAsBoolean() || settingsContextField == null) return;
        if (settingsInlineError != null) settingsInlineError.setText("");
        try {
            InferenceSettings next = readFieldsFromUi();
            ImageSettings nextImages = bundledImages.readForBundledSave();
            store.save(next, () -> {
                if (host.isHostFinishing()) return;
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager) host.settingsActivity()
                                .getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
                if (imm != null && settingsContextField != null) {
                    imm.hideSoftInputFromWindow(settingsContextField.getWindowToken(), 0);
                }
                onSettingsSaved.accept(next);
                configureEngine.accept(next);
                // Quiet image persist so it cannot race and overwrite the inference summary
                // that InferenceSettingsE2eTest matches exactly on chat_status.
                bundledImages.persistBundledQuiet(nextImages);
                updateControls.run();
                chatStatus.accept(next.summary());
            }, failure -> {
                if (host.isHostFinishing()) return;
                if (settingsInlineError != null)
                    settingsInlineError.setText("Settings were not saved: " + failure);
            });
        } catch (NumberFormatException invalid) {
            if (settingsInlineError != null)
                settingsInlineError.setText("Enter whole numbers for all settings.");
        } catch (IllegalArgumentException invalid) {
            if (settingsInlineError != null) settingsInlineError.setText(invalid.getMessage());
            chatStatus.accept(invalid.getMessage());
        }
    }

    /** Pure-Java serialized auto-save controller for boolean InferenceSettings checkboxes (JVM-testable). */
    static final class BooleanSettingToggle {
        interface StoreSave {
            void save(InferenceSettings settings, Runnable onSuccess, Consumer<String> onFailure);
        }

        private final Supplier<InferenceSettings> currentSettings;
        private final Predicate<InferenceSettings> readFlag;
        private final BiFunction<InferenceSettings, Boolean, InferenceSettings> applyFlag;
        private final BooleanSupplier activityBusy;
        private final BooleanSupplier settingsLoaded;
        private final BooleanSupplier hostFinishing;
        private final StoreSave saveStore;
        private final Consumer<Boolean> setCheckedQuietly;
        private final Consumer<InferenceSettings> onSettingsSaved;
        private final Consumer<InferenceSettings> configureEngine;
        private final Runnable updateControls;
        private final Consumer<CharSequence> chatStatus;
        private final Consumer<String> inlineError;
        private long saveSeq;

        BooleanSettingToggle(Supplier<InferenceSettings> currentSettings,
                Predicate<InferenceSettings> readFlag,
                BiFunction<InferenceSettings, Boolean, InferenceSettings> applyFlag,
                BooleanSupplier activityBusy, BooleanSupplier settingsLoaded,
                BooleanSupplier hostFinishing, StoreSave saveStore,
                Consumer<Boolean> setCheckedQuietly,
                Consumer<InferenceSettings> onSettingsSaved,
                Consumer<InferenceSettings> configureEngine,
                Runnable updateControls,
                Consumer<CharSequence> chatStatus,
                Consumer<String> inlineError) {
            this.currentSettings = currentSettings;
            this.readFlag = readFlag;
            this.applyFlag = applyFlag;
            this.activityBusy = activityBusy;
            this.settingsLoaded = settingsLoaded;
            this.hostFinishing = hostFinishing;
            this.saveStore = saveStore;
            this.setCheckedQuietly = setCheckedQuietly;
            this.onSettingsSaved = onSettingsSaved;
            this.configureEngine = configureEngine;
            this.updateControls = updateControls;
            this.chatStatus = chatStatus;
            this.inlineError = inlineError;
        }

        void onUserToggled(boolean checked) {
            if (activityBusy.getAsBoolean() || !settingsLoaded.getAsBoolean()) {
                setCheckedQuietly.accept(readFlag.test(currentSettings.get()));
                return;
            }
            inlineError.accept("");
            // Build from currentSettings only so toggling a checkbox never silently commits
            // unconfirmed edits in the ctx/threads/tokens inputs. Do not early-return when
            // readFlag(current) == checked because an earlier async save may still be in
            // flight (rapid off->on->off); DataStore serializes edits so the last save wins.
            InferenceSettings current = currentSettings.get();
            final InferenceSettings toSave = applyFlag.apply(current, checked);
            final long seq = ++saveSeq;
            saveStore.save(toSave, () -> {
                if (hostFinishing.getAsBoolean()) return;
                onSettingsSaved.accept(toSave);
                configureEngine.accept(toSave);
                updateControls.run();
                if (seq == saveSeq) {
                    chatStatus.accept(toSave.summary());
                }
            }, failure -> {
                if (hostFinishing.getAsBoolean()) return;
                if (seq == saveSeq) {
                    setCheckedQuietly.accept(readFlag.test(currentSettings.get()));
                    inlineError.accept("Settings were not saved: " + failure);
                }
            });
        }
    }

    /** Pure-Java state controller for the Prompt lookup auto-save checkbox (JVM-testable). */
    static final class PromptLookupToggle {
        interface StoreSave {
            void save(InferenceSettings settings, Runnable onSuccess, Consumer<String> onFailure);
        }

        private final BooleanSettingToggle delegate;

        PromptLookupToggle(Supplier<InferenceSettings> currentSettings,
                BooleanSupplier activityBusy, BooleanSupplier settingsLoaded,
                BooleanSupplier hostFinishing, StoreSave saveStore,
                Consumer<Boolean> setCheckedQuietly,
                Consumer<InferenceSettings> onSettingsSaved,
                Consumer<InferenceSettings> configureEngine,
                Runnable updateControls,
                Consumer<CharSequence> chatStatus,
                Consumer<String> inlineError) {
            this.delegate = new BooleanSettingToggle(
                    currentSettings,
                    s -> s.promptLookup,
                    (current, checked) -> new InferenceSettings(
                            current.contextTokens, current.threads, current.maxTokens,
                            checked, current.reasoningLevel, current.gpuBackend),
                    activityBusy, settingsLoaded, hostFinishing,
                    saveStore::save, setCheckedQuietly, onSettingsSaved,
                    configureEngine, updateControls, chatStatus, inlineError);
        }

        void onUserToggled(boolean checked) {
            delegate.onUserToggled(checked);
        }
    }

    /** Pure-Java serialized auto-save controller for the GPU backend selector (JVM-testable). */
    static final class GpuBackendSelector {
        private final Supplier<InferenceSettings> currentSettings;
        private final BooleanSupplier activityBusy;
        private final BooleanSupplier settingsLoaded;
        private final BooleanSupplier hostFinishing;
        private final BooleanSettingToggle.StoreSave saveStore;
        private final Consumer<GpuBackend> setSelectionQuietly;
        private final Consumer<InferenceSettings> onSettingsSaved;
        private final Consumer<InferenceSettings> configureEngine;
        private final Runnable updateControls;
        private final Consumer<CharSequence> chatStatus;
        private final Consumer<String> inlineError;
        private long saveSeq;

        GpuBackendSelector(Supplier<InferenceSettings> currentSettings,
                BooleanSupplier activityBusy, BooleanSupplier settingsLoaded,
                BooleanSupplier hostFinishing, BooleanSettingToggle.StoreSave saveStore,
                Consumer<GpuBackend> setSelectionQuietly,
                Consumer<InferenceSettings> onSettingsSaved,
                Consumer<InferenceSettings> configureEngine,
                Runnable updateControls,
                Consumer<CharSequence> chatStatus,
                Consumer<String> inlineError) {
            this.currentSettings = currentSettings;
            this.activityBusy = activityBusy;
            this.settingsLoaded = settingsLoaded;
            this.hostFinishing = hostFinishing;
            this.saveStore = saveStore;
            this.setSelectionQuietly = setSelectionQuietly;
            this.onSettingsSaved = onSettingsSaved;
            this.configureEngine = configureEngine;
            this.updateControls = updateControls;
            this.chatStatus = chatStatus;
            this.inlineError = inlineError;
        }

        void onUserSelected(GpuBackend backend) {
            GpuBackend chosen = backend == null ? GpuBackend.OFF : backend;
            if (activityBusy.getAsBoolean() || !settingsLoaded.getAsBoolean()) {
                setSelectionQuietly.accept(currentSettings.get().gpuBackend);
                return;
            }
            inlineError.accept("");
            setSelectionQuietly.accept(chosen);
            InferenceSettings current = currentSettings.get();
            final InferenceSettings toSave = new InferenceSettings(
                    current.contextTokens, current.threads, current.maxTokens,
                    current.promptLookup, current.reasoningLevel, chosen);
            final long seq = ++saveSeq;
            saveStore.save(toSave, () -> {
                if (hostFinishing.getAsBoolean()) return;
                onSettingsSaved.accept(toSave);
                configureEngine.accept(toSave);
                updateControls.run();
                if (seq == saveSeq) {
                    chatStatus.accept(toSave.summary());
                }
            }, failure -> {
                if (hostFinishing.getAsBoolean()) return;
                if (seq == saveSeq) {
                    setSelectionQuietly.accept(currentSettings.get().gpuBackend);
                    inlineError.accept("Settings were not saved: " + failure);
                }
            });
        }
    }

    private PromptLookupToggle promptLookupToggle;
    private GpuBackendSelector gpuBackendSelector;

    private RuntimePreferences runtimePrefs() {
        if (cachedRuntimePrefs == null) {
            cachedRuntimePrefs = new RuntimePreferences(host.settingsActivity());
        }
        return cachedRuntimePrefs;
    }

    void paintControls(boolean busy) {
        boolean enabled = !busy && settingsLoaded.getAsBoolean();
        if (promptLookupBox != null) {
            promptLookupBox.setEnabled(enabled);
        }
        RuntimePreferences rp = runtimePrefs();
        String draftPath = rp.draftModelPath();
        String activeDraft = draftHooks == null ? "" : draftHooks.activeDraftLabel();
        if (draftPickButton != null) {
            draftPickButton.setEnabled(enabled);
        }
        if (draftClearButton != null) {
            draftClearButton.setEnabled(enabled && !draftPath.isEmpty());
        }
        if (draftModelStatus != null) {
            draftModelStatus.setText(formatDraftStatus(rp, draftPath, activeDraft));
        }
        if (settingsBuildInfo != null) {
            String key = draftPath + "|" + (activeDraft == null ? "" : activeDraft) + "|" + modelHandle.get();
            if (!key.equals(lastPaintedBuildInfoKey)) {
                lastPaintedBuildInfoKey = key;
                settingsBuildInfo.setText(safeNativeBuildInfo());
            }
        }
        if (gpuOffButton != null) gpuOffButton.setEnabled(enabled);
        if (gpuVulkanButton != null) gpuVulkanButton.setEnabled(enabled);
        if (gpuOpenClButton != null) gpuOpenClButton.setEnabled(enabled);
    }

    private String formatDraftStatus() {
        RuntimePreferences rp = runtimePrefs();
        String active = draftHooks == null ? "" : draftHooks.activeDraftLabel();
        return formatDraftStatus(rp, rp.draftModelPath(), active);
    }

    private String formatDraftStatus(RuntimePreferences rp, String path, String active) {
        if (path == null || path.isEmpty()) {
            return host.getString(R.string.draft_model_none);
        }
        String name = rp.draftModelName();
        if (name == null || name.isEmpty()) {
            name = new java.io.File(path).getName();
        }
        if (active != null && !active.isEmpty()) {
            return name + " (" + active + ")";
        }
        return name;
    }

    private void setPromptLookupCheckedQuietly(boolean checked) {
        if (promptLookupBox == null) return;
        bindingFields = true;
        try {
            promptLookupBox.setChecked(checked);
        } finally {
            bindingFields = false;
        }
    }

    private void setGpuBackendQuietly(GpuBackend backend) {
        selectedGpuBackend = backend == null ? GpuBackend.OFF : backend;
        highlightGpuBackend(selectedGpuBackend);
    }

    private void savePromptLookupToggle(boolean checked) {
        if (bindingFields) return;
        if (promptLookupToggle == null) {
            promptLookupToggle = new PromptLookupToggle(
                    currentSettings,
                    activityBusy,
                    settingsLoaded,
                    host::isHostFinishing,
                    store::save,
                    this::setPromptLookupCheckedQuietly,
                    onSettingsSaved,
                    configureEngine,
                    updateControls,
                    chatStatus,
                    message -> {
                        if (settingsInlineError != null) settingsInlineError.setText(message);
                    });
        }
        promptLookupToggle.onUserToggled(checked);
    }

    private Button gpuBackendChoice(GpuBackend backend, int labelRes, int viewId) {
        Button choice = host.button(host.getString(labelRes));
        choice.setId(viewId);
        StillwaterUi.outlined(choice);
        choice.setOnClickListener(v -> selectGpuBackend(backend));
        return choice;
    }

    private void selectGpuBackend(GpuBackend backend) {
        if (bindingFields) return;
        if (gpuBackendSelector == null) {
            gpuBackendSelector = new GpuBackendSelector(
                    currentSettings,
                    activityBusy,
                    settingsLoaded,
                    host::isHostFinishing,
                    store::save,
                    this::setGpuBackendQuietly,
                    onSettingsSaved,
                    configureEngine,
                    updateControls,
                    chatStatus,
                    message -> {
                        if (settingsInlineError != null) settingsInlineError.setText(message);
                    });
        }
        gpuBackendSelector.onUserSelected(backend);
    }

    private void highlightGpuBackend(GpuBackend selected) {
        if (gpuOffButton != null) StillwaterUi.segmented(gpuOffButton, selected == GpuBackend.OFF);
        if (gpuVulkanButton != null) StillwaterUi.segmented(gpuVulkanButton, selected == GpuBackend.VULKAN);
        if (gpuOpenClButton != null) StillwaterUi.segmented(gpuOpenClButton, selected == GpuBackend.OPENCL);
    }

    private Button reasoningChoice(ReasoningLevel level, int labelRes, int viewId) {
        Button choice = host.button(host.getString(labelRes));
        choice.setId(viewId);
        StillwaterUi.outlined(choice);
        choice.setOnClickListener(v -> {
            if (activityBusy.getAsBoolean() || !settingsLoaded.getAsBoolean()) return;
            selectedReasoningLevel = level;
            highlightReasoning(level);
            InferenceSettings current = currentSettings.get();
            InferenceSettings next;
            try {
                next = readFieldsFromUi();
            } catch (RuntimeException ignored) {
                next = new InferenceSettings(current.contextTokens, current.threads,
                        current.maxTokens, current.promptLookup, level, current.gpuBackend);
            }
            final InferenceSettings toSave = next;
            store.save(toSave, () -> {
                if (host.isHostFinishing()) return;
                onSettingsSaved.accept(toSave);
                configureEngine.accept(toSave);
                updateControls.run();
                chatStatus.accept(toSave.summary());
            }, failure -> {
                if (host.isHostFinishing()) return;
                if (settingsInlineError != null)
                    settingsInlineError.setText("Settings were not saved: " + failure);
            });
        });
        return choice;
    }

    private void highlightReasoning(ReasoningLevel selected) {
        if (reasoningAutoButton == null) return;
        StillwaterUi.segmented(reasoningAutoButton, selected == ReasoningLevel.AUTO);
        StillwaterUi.segmented(reasoningOffButton, selected == ReasoningLevel.OFF);
        StillwaterUi.segmented(reasoningLowButton, selected == ReasoningLevel.LOW);
        StillwaterUi.segmented(reasoningMediumButton, selected == ReasoningLevel.MEDIUM);
        StillwaterUi.segmented(reasoningHighButton, selected == ReasoningLevel.HIGH);
    }

    private InferenceSettings readFieldsFromUi() {
        GpuBackend backend = gpuOffButton == null ? currentSettings.get().gpuBackend : selectedGpuBackend;
        return new InferenceSettings(
                Integer.parseInt(settingsContextField.getText().toString()),
                Integer.parseInt(settingsThreadsField.getText().toString()),
                Integer.parseInt(settingsTokensField.getText().toString()),
                promptLookupBox == null || promptLookupBox.isChecked(),
                selectedReasoningLevel,
                backend);
    }

    private void runInlineBenchmark() {
        if (host.isHostFinishing() || benchmarkRunning || activityBusy.getAsBoolean() || generating.getAsBoolean()) {
            return;
        }
        long handle = modelHandle.get();
        if (handle == 0L) {
            if (settingsBenchResult != null)
                settingsBenchResult.setText(host.getString(R.string.benchmark_need_model));
            return;
        }
        InferenceSettings limits = currentSettings.get();
        try {
            if (settingsLoaded.getAsBoolean() && settingsContextField != null) {
                limits = readFieldsFromUi();
            }
        } catch (RuntimeException ignored) {
            limits = currentSettings.get();
        }
        final InferenceSettings benchLimits = limits;
        benchmarkRunning = true;
        if (settingsBenchResult != null)
            settingsBenchResult.setText(host.getString(R.string.benchmark_running));
        updateControls.run();
        worker.execute(() -> {
            String report;
            try {
                report = NativeBridge.runBenchmark(handle, benchLimits);
            } catch (Throwable e) {
                report = "Benchmark failed: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
            final String text = report == null ? "Benchmark returned no result." : report;
            host.settingsMainHandler().post(() -> {
                benchmarkRunning = false;
                if (host.isHostFinishing()) return;
                if (settingsBenchResult != null) settingsBenchResult.setText(text);
                updateControls.run();
            });
        });
    }

    private void copyBenchmarkResults() {
        if (settingsBenchResult == null) return;
        CharSequence text = settingsBenchResult.getText();
        if (text == null || text.length() == 0) return;
        Context context = host.settingsActivity();
        android.content.ClipboardManager clipboard =
                (android.content.ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) return;
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Hanami benchmark", text));
        chatStatus.accept(host.getString(R.string.benchmark_copied));
    }

    private static String safeNativeBuildInfo() {
        try {
            return NativeBridge.nativeBuildInfo();
        } catch (UnsatisfiedLinkError | Exception ignored) {
            return "Native build info unavailable until the library loads.";
        }
    }

    private static boolean safeIsVulkanBuildEnabled() {
        try {
            return NativeBridge.isVulkanBuildEnabled();
        } catch (UnsatisfiedLinkError | Exception ignored) {
            return false;
        }
    }

    private static boolean safeIsOpenClBuildEnabled() {
        try {
            return NativeBridge.isOpenClBuildEnabled();
        } catch (UnsatisfiedLinkError | Exception ignored) {
            return false;
        }
    }
}
