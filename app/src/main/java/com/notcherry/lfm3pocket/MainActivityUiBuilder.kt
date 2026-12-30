package com.notcherry.lfm3pocket

import android.Manifest
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Function
import java.util.function.IntSupplier
import java.util.function.Predicate
import java.util.function.Supplier

/**
 * Chat/settings view construction and control painting for [MainActivity],
 * extracted verbatim from the thin-host split (batch 56). Section instances
 * and view references are stored back on the host in the original order;
 * callbacks read host state at call time exactly as the Java lambdas did.
 */
internal class MainActivityUiBuilder(
    private val host: MainActivity,
) {
    private var bottomNavigation: BottomNavigationView? = null
    private var reflexSettingsSection: ReflexSettingsSection? = null

    @Suppress("LongMethod") // Verbatim view construction from MainActivity.
    fun buildUi() {
        val surface = StillwaterUi.SURFACE
        val ink = StillwaterUi.INK
        val inkMuted = StillwaterUi.MUTED
        val accent = StillwaterUi.CANDLE

        val root = LinearLayout(host)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(surface)
        // One skeleton (docs/design-standards.md): the content column
        // carries the single 16dp screen margin; the bottom navigation
        // sits full-bleed below it and owns the navigation-bar inset,
        // so its bounds are identical on chat/settings and on the
        // Compose hosts (Home/Tasks/History/Voice).
        StillwaterUi.applySystemAndImeInsets(
            host,
            root,
            0,
            host.dp(6),
            0,
            0,
            Consumer { imeVisible ->
                if (host.chatShellSection != null) host.chatShellSection.setImeVisible(imeVisible)
                // The keyboard owns the bottom edge while it is up.
                bottomNavigation?.visibility = if (imeVisible) View.GONE else View.VISIBLE
            },
            bottomInsetOwnedByChild = true,
        )
        val content = LinearLayout(host)
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(host.dp(16), 0, host.dp(16), host.dp(8))
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        host.chatShellSection =
            ChatShellSection(
                host,
                ChatShellSection.Deps(
                    Supplier { host.historyTitle },
                    BooleanSupplier { host.searchEnabled },
                    Runnable { host.requestNewChat(false) },
                    Runnable { host.setSettingsOpen(true) },
                    Runnable { host.showSearchSettings() },
                    Runnable {
                        ModelQuickSwitcherDialog.showForActivity(
                            host,
                            host.modelImportCoordinator,
                            host.runtime,
                            host.isBusy(),
                            Runnable { host.setSettingsOpen(true) },
                        )
                    },
                    ChatShellSection.ChatPanelDeps(
                        Predicate { text -> host.send(text) },
                        Runnable { host.stopActiveWork() },
                        Runnable { host.onChatPanelNewChat() },
                        Consumer { turnId -> host.onChatPanelRetryTurn(turnId) },
                        Runnable { host.requestCompact() },
                        Consumer { ref ->
                            val err = AttachmentViewer.open(host, ref)
                            if (!err.isNullOrEmpty()) host.setChatStatus(err)
                        },
                        Runnable {
                            if (host.session != null) host.session.clearActiveDocuments()
                        },
                        Runnable {
                            if (host.session != null) host.session.clearActiveImages()
                        },
                        Consumer { recipe -> host.recipeActions.onRecipe(recipe) },
                        Consumer { repair -> host.recipeActions.onRepair(repair) },
                    ),
                ),
            )
        host.chatShellSection.mountChrome(content, ink, inkMuted)

        host.settingsHost = buildSettingsHost(surface, ink, inkMuted, accent)
        host.settingsHost.visibility = View.GONE
        content.addView(host.settingsHost, LinearLayout.LayoutParams(-1, 0, 1f))

        // --- Chat shell (primary viewport) ---
        host.chatShellSection.mountViewport(content, surface)
        host.chatPanel = host.chatShellSection.chatPanel()
        host.photoButton = host.chatShellSection.photoButton()
        host.cameraButton = host.chatShellSection.cameraButton()
        host.cameraChatButton = host.chatShellSection.cameraChatButton()
        host.documentButton = host.chatShellSection.documentButton()

        // Constant text bottom navigation, below chat and settings alike.
        val navigation = BottomNavigationView(host) { tab -> onNavTabSelected(tab) }
        bottomNavigation = navigation
        root.addView(navigation, LinearLayout.LayoutParams(-1, -2))

        host.setContentView(root)

        host.photoButton.setOnClickListener { host.pickPhoto() }
        host.cameraButton.setOnClickListener { host.takePhoto() }
        host.cameraChatButton?.setOnClickListener { host.openCameraChat() }
        host.documentButton.setOnClickListener { host.pickDocument() }
        host.chatShellSection.bindVoiceToggle(Runnable { host.voiceCoordinator.onRecordClicked() })
        host.chatShellSection.bindSpeakToggle(Runnable { host.voiceCoordinator.toggleSpokenReply() })
        // Keep Settings open across interface-size recreate via EXTRA_OPEN_SETTINGS only.
        // Do not persist settings_open in savedInstanceState — InferenceSettingsE2eTest and
        // other recreate paths expect to return to chat after scenario.recreate().
        if (host.intent != null && host.intent.getBooleanExtra(MainActivity.EXTRA_OPEN_SETTINGS, false)) {
            host.setSettingsOpen(true)
        }
        host.applyDraft(host.intent)
        host.recipeActions.handleIntent(host.intent)
        observeRecommendedModelDownload()
    }

    private fun observeRecommendedModelDownload() {
        host.lifecycleScope.launch {
            RecommendedModelDownloadTask.state.collect { state ->
                if (state is RecommendedDownloadState.Completed && !host.destroyed) {
                    RecommendedModelDownloadTask.clearTerminalState()
                    if (!host.isBusy() && host.modelHandle() == 0L) {
                        host.modelImportCoordinator.loadSavedModel(state.modelId)
                        host.setSettingsOpen(false)
                    }
                    host.updateControls()
                }
            }
        }
    }

    @Suppress("LongMethod") // Verbatim settings construction from MainActivity.
    private fun buildSettingsHost(surface: Int, ink: Int, inkMuted: Int, accent: Int): LinearLayout {
        val settingsRoot = LinearLayout(host)
        settingsRoot.orientation = LinearLayout.VERTICAL
        settingsRoot.setBackgroundColor(surface)
        host.settingsNavigation = SettingsNavigationController(host)
        host.settingsNavigation.mountHeader(settingsRoot, ink)

        val configuration = LinearLayout(host)
        configuration.orientation = LinearLayout.VERTICAL
        // Bottom padding clears the constant navigation bar so the last
        // list row / section control is never clipped by it.
        configuration.setPadding(0, 0, 0, host.dp(32))
        host.settingsNavigation.mountGroups(configuration)
        val normalGroup =
            requireNotNull(host.settingsNavigation.normalContainer()) {
                "Settings normal group missing after mountGroups"
            }
        val advancedGroup =
            requireNotNull(host.settingsNavigation.advancedContainer()) {
                "Settings advanced group missing after mountGroups"
            }

        host.modelImportSection =
            ModelImportSettingsSection(
                host,
                ModelImportSettingsSection.Deps(
                    Runnable { host.pickModel() },
                    Runnable { host.pickMmproj() },
                    Runnable { host.pickExternalModel(MainActivity.OPEN_MODEL_URI) },
                    Runnable {
                        host.pendingProjectorTargetModelId = ""
                        host.pickExternalModel(MainActivity.OPEN_MMPROJ_URI)
                    },
                    Runnable { host.modelImportCoordinator.reloadSelectedModel() },
                    Runnable { host.modelImportCoordinator.unloadSelectedModel() },
                    Runnable { host.showInferenceSettings() },
                    ModelQuickSwitcherDialog.createHubCallbacks(
                        host,
                        host.modelImportCoordinator,
                        object : ModelQuickSwitcherDialog.ProjectorLaunchHook {
                            override fun launch(
                                externalUri: Boolean,
                                targetModelId: String,
                            ) {
                                host.pendingProjectorTargetModelId = targetModelId
                                if (externalUri) {
                                    host.pickExternalModel(MainActivity.OPEN_MMPROJ_URI)
                                } else {
                                    host.pickModel(MainActivity.PICK_MMPROJ)
                                }
                            }
                        },
                    ),
                ),
            )
        host.modelImportSection.mount(normalGroup, accent)

        host.appearanceSettings = AppearanceSettingsSection(host)
        host.appearanceSettings.mount(normalGroup, ink, inkMuted)
        LanguageSettingsSection(host).mount(normalGroup, ink)
        host.searchSettingsSection =
            SearchSettingsSection(
                host,
                SearchSettingsSection.Deps(
                    Supplier<SearchConfig?> { host.searchConfig },
                    Function<SearchProvider, String?> { provider ->
                        SearchConfig.readApiKey(host.pocketPreferences(), provider)
                    },
                    Consumer { nextConfig ->
                        host.searchConfig = nextConfig
                        host.searchEndpoint = nextConfig.endpoint
                        host.searchEnabled = nextConfig.enabled
                        SearchConfig.saveToPreferences(host.pocketPreferences(), nextConfig)
                    },
                    // Web-search mode shows in the chat header pill;
                    // there is no mode strip above the composer (#567).
                    Consumer { host.updateControls() },
                    Runnable { host.updateControls() },
                    BooleanSupplier { host.isBusy() },
                    Runnable { host.showSearchSettings() },
                    Consumer { message -> host.setChatStatus(message) },
                    host.ioWorker,
                    Consumer { runnable -> host.runOnUiThread(runnable) },
                ),
            )
        host.searchSettingsSection.mount(normalGroup, ink, inkMuted)
        host.workspaceSettingsSection =
            WorkspaceSettingsSection(
                host,
                WorkspaceSettingsSection.Deps(
                    Supplier { RuntimePreferences(host) },
                    Runnable { host.pickWorkspaceFolder() },
                    Consumer { message -> host.setChatStatus(message) },
                    // updateControls() re-reads workspaceTreeUri() into the
                    // starter-recipe environment, so the vault card flips to
                    // Ready right after the folder grant (#535).
                    Runnable { host.updateControls() },
                ),
            )
        host.workspaceSettingsSection.mount(normalGroup, ink)
        DefaultAssistantSettingsSection(
            host,
            DefaultAssistantSettingsSection.Deps(
                Consumer { intent -> host.startActivity(intent) },
                Consumer { intent -> host.startActivityForResult(intent, MainActivity.REQUEST_ASSISTANT_ROLE) },
                Consumer { message -> host.setChatStatus(message) },
            ),
        ).mount(normalGroup, inkMuted)

        host.imageSettingsSection =
            ImageSettingsSection(
                host,
                host.imageSettingsStore,
                Supplier { host.imageSettings },
                Consumer { validated ->
                    host.imageSettings = validated
                    host.imageSettingsLoaded = true
                },
                Consumer { message -> host.setChatStatus(message) },
            )
        host.inferenceSettingsSection =
            InferenceSettingsSection(
                host,
                host.settingsStore,
                Supplier { host.inferenceSettings },
                Consumer { validated -> host.inferenceSettings = validated },
                Consumer { settings -> host.inferenceEngine.configure(settings) },
                BooleanSupplier { host.settingsLoaded },
                BooleanSupplier { host.isBusy() },
                BooleanSupplier { host.generating },
                Supplier { host.modelHandle() },
                host.worker,
                Runnable { host.updateControls() },
                object : InferenceSettingsSection.BundledImageSettings {
                    override fun readForBundledSave(): ImageSettings =
                        if (host.imageSettingsSection == null) {
                            host.imageSettings
                        } else {
                            host.imageSettingsSection.readForInlineInferenceSave()
                        }

                    override fun persistBundledQuiet(next: ImageSettings) {
                        if (host.imageSettingsSection != null) host.imageSettingsSection.persist(next, false)
                    }
                },
                Consumer { message -> host.setChatStatus(message) },
                object : InferenceSettingsSection.DraftModelHooks {
                    override fun onPickDraftModel() {
                        host.pickModel(MainActivity.PICK_DRAFT_MODEL)
                    }

                    override fun onClearDraftModel() {
                        host.modelImportCoordinator.clearDraftModel()
                    }

                    override fun activeDraftLabel(): String =
                        if (host.runtime == null) "" else host.runtime.activeDraftLabel()
                },
            )
        host.inferenceSettingsSection.mount(advancedGroup, ink, inkMuted)
        host.imageSettingsSection.mount(advancedGroup, ink, inkMuted)
        host.backgroundSettingsSection =
            BackgroundSettingsSection(
                host,
                BackgroundSettingsSection.Deps(
                    Supplier { RuntimePreferences(host) },
                    { keep, idle, lock, loopback ->
                        host.runtime.updateBackgroundSettings(keep, idle, lock, loopback)
                    },
                    Supplier { host.runtime.loopbackToken() },
                    IntSupplier { host.runtime.loopbackPort() },
                    Consumer { message -> host.setChatStatus(message) },
                ),
            )
        host.backgroundSettingsSection.mount(advancedGroup, ink, inkMuted)
        host.integrationsSettingsSection =
            IntegrationsSettingsSection(
                host,
                IntegrationsSettingsSection.Deps(
                    Supplier { RuntimePreferences(host) },
                    Runnable {
                        if (host.runtime != null) host.runtime.refreshVoiceAvailability()
                        host.updateControls()
                    },
                    Runnable { host.calendarPickerHelper.pickCalendarTarget() },
                    Runnable { host.pickWhistleModel() },
                    Runnable { host.modelDownloadDialogs.downloadCactusWhistleModel() },
                    Runnable { host.pickMirageModel() },
                    Runnable { host.modelDownloadDialogs.downloadMirageModel() },
                    Runnable { host.pickTsttModel() },
                    Runnable { host.modelDownloadDialogs.downloadTsttModel() },
                    Runnable { host.modelDownloadDialogs.downloadTinyVocaPack() },
                    Consumer { runnable -> host.runOnUiThread(runnable) },
                    Consumer { message -> host.setChatStatus(message) },
                ),
            )
        host.integrationsSettingsSection.mount(advancedGroup, ink, inkMuted)
        val app = host.application as Lfm3PocketApplication
        host.externalToolsSection =
            ExternalToolsSettingsSection(
                host,
                ExternalToolsSettingsSection.Deps(
                    Supplier { app.customShortcutStore() },
                    Supplier { app.mcpToolProvider() },
                    Runnable {
                        host.requestPermissions(
                            arrayOf(Manifest.permission.READ_CONTACTS),
                            MainActivity.REQUEST_READ_CONTACTS,
                        )
                    },
                    host.ioWorker,
                    Consumer { runnable -> host.runOnUiThread(runnable) },
                    Consumer { message -> host.setChatStatus(message) },
                ),
            )
        host.externalToolsSection.mount(advancedGroup, ink)
        host.crashLogSettingsSection =
            CrashLogSettingsSection(
                host,
                CrashLogSettingsSection.Deps(
                    Consumer { message -> host.setChatStatus(message) },
                    Supplier {
                        CrashLogSettingsSection.collectDeviceInfo(
                            host,
                            host.runtime.loadedPath(),
                            !host.runtime.loadedProjectorKey().isEmpty(),
                            host.inferenceSettings,
                        )
                    },
                    Supplier { app.processingTelemetry() },
                    Supplier { app.diagnostics() },
                    host.ioWorker,
                    Consumer { runnable -> host.runOnUiThread(runnable) },
                ),
            )
        host.crashLogSettingsSection.mount(advancedGroup, ink, inkMuted)
        val reflex = ReflexSettingsSection(host, app.reflexStore(), host.ioWorker)
        reflexSettingsSection = reflex
        reflex.mount(advancedGroup, ink, inkMuted)

        val configurationScroll = ScrollView(host)
        configurationScroll.id = R.id.model_configuration_scroll
        configurationScroll.setBackgroundColor(surface)
        configurationScroll.scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
        configurationScroll.clipToPadding = false
        configurationScroll.setPadding(0, host.dp(10), 0, host.dp(24))
        configurationScroll.addView(configuration)
        // Settings as screens: search + rows (title + human value +
        // chevron) opening one section screen each. Values refresh on
        // open; file details stay inside Model.
        host.settingsNavigation.mountSearchAndIndex(
            settingsRoot,
            configurationScroll,
            mapOf(
                host.getString(R.string.model_heading) to {
                    if (host.modelHandle() != 0L) {
                        host.getString(R.string.settings_value_ready)
                    } else {
                        host.getString(R.string.settings_value_not_ready)
                    }
                },
                host.getString(R.string.appearance_heading) to {
                    host.getString(
                        R.string.interface_size_percent,
                        InterfaceSize.percent(InterfaceSize.read(host)),
                    )
                },
                host.getString(R.string.language_heading) to {
                    AppLanguage.selectedTag(host)?.let { tag ->
                        java.util.Locale.forLanguageTag(tag)
                            .getDisplayLanguage(java.util.Locale.forLanguageTag(tag))
                    } ?: host.getString(R.string.language_system)
                },
                host.getString(R.string.search_heading) to {
                    val cfg = host.searchConfig
                    cfg.provider.displayName + " \u2022 " + host.getString(
                        if (cfg.enabled) R.string.settings_value_on else R.string.settings_value_off,
                    )
                },
                host.getString(R.string.workspace_heading) to {
                    if (RuntimePreferences(host).workspaceTreeUri().isBlank()) {
                        host.getString(R.string.settings_value_off)
                    } else {
                        host.getString(R.string.settings_value_on)
                    }
                },
                host.getString(R.string.inference_heading) to {
                    if (host.settingsLoaded) {
                        host.getString(
                            R.string.settings_value_context,
                            host.inferenceSettings.contextTokens,
                        )
                    } else {
                        host.getString(R.string.inference_settings_loading)
                    }
                },
                host.getString(R.string.settings_images_heading).uppercase(java.util.Locale.getDefault()) to {
                    host.getString(
                        if (host.imageSettings.enabled) {
                            R.string.settings_value_on
                        } else {
                            R.string.settings_value_off
                        },
                    )
                },
            ),
        )
        settingsRoot.addView(configurationScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return settingsRoot
    }

    fun setSettingsOpen(open: Boolean) {
        host.settingsOpen = open
        if (!open && host.intent != null) {
            // Interface-size recreate sets EXTRA_OPEN_SETTINGS; clear it when the user leaves
            // Settings so a later scenario.recreate() returns to chat.
            host.intent.removeExtra(MainActivity.EXTRA_OPEN_SETTINGS)
            host.intent.removeExtra(MainActivity.EXTRA_SETTINGS_SECTION_HEADING)
        }
        if (host.settingsHost != null) {
            host.settingsHost.visibility = if (open) View.VISIBLE else View.GONE
        }
        host.settingsNavigation?.onSettingsVisibilityChanged(open)
        if (host.chatShellSection != null) host.chatShellSection.hideChatUiWhenSettingsOpen(open)
        bottomNavigation?.setActive(if (open) NavTab.SETTINGS else NavTab.CHAT)
        if (open) {
            syncInlineSettingsFields()
            if (host.settingsOpen) host.settingsNavigation?.refreshValues()
            // Home Reflex candidate card: land on the Reflexes screen.
            // Consumed once so a recreate stays put.
            if (host.intent?.getStringExtra(BottomNavIntents.EXTRA_SETTINGS_SECTION) ==
                BottomNavIntents.SECTION_REFLEXES
            ) {
                host.intent.removeExtra(BottomNavIntents.EXTRA_SETTINGS_SECTION)
                host.settingsNavigation?.showSection(
                    host.getString(R.string.settings_reflex_heading),
                )
            }
            // Interface-size / language recreate: return to the section
            // screen the user was on, not the list.
            val restoreHeading =
                host.intent?.getStringExtra(MainActivity.EXTRA_SETTINGS_SECTION_HEADING)
            if (!restoreHeading.isNullOrBlank()) {
                host.intent.removeExtra(MainActivity.EXTRA_SETTINGS_SECTION_HEADING)
                host.settingsNavigation?.showSection(restoreHeading)
            }
        }
    }

    private fun onNavTabSelected(tab: NavTab) {
        when (tab) {
            NavTab.CHAT -> setSettingsOpen(false)
            NavTab.SETTINGS -> setSettingsOpen(true)
            NavTab.TASKS -> host.startActivity(BottomNavIntents.tasks(host))
            NavTab.HISTORY -> host.startActivity(BottomNavIntents.history(host))
            NavTab.VOICE -> host.startActivity(BottomNavIntents.voice(host))
        }
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod") // Verbatim control painting from MainActivity.
    fun updateControls() {
        if (host.settingsOpen) host.settingsNavigation?.refreshValues()
        val busyNow = host.isBusy()
        val modelLoading =
            (host.runtime != null && host.runtime.isLoading()) ||
                (host.modelImportCoordinator != null && host.modelImportCoordinator.isLoadingModel())
        val modelUnloading =
            (host.runtime != null && host.runtime.isUnloading()) ||
                (host.modelImportCoordinator != null && host.modelImportCoordinator.isUnloadingModel())
        val modelReady = host.modelHandle() != 0L && !modelLoading && !modelUnloading
        val modelState = host.modelImportCoordinator.currentUiState(modelReady, modelLoading)

        if (host.searchSettingsSection != null) host.searchSettingsSection.paintWebSearchControl(busyNow)
        if (host.inferenceSettingsSection != null) host.inferenceSettingsSection.paintControls(busyNow)
        if (host.chatShellSection != null) {
            host.chatShellSection.paintModePill(host.searchEnabled)
            host.chatShellSection.paintQuietDockControls(busyNow)
        }
        if (host.modelImportSection != null) host.modelImportSection.paintImportButtons(busyNow)
        host.photoButton.isEnabled = !busyNow
        host.cameraButton.isEnabled = !busyNow
        if (host.cameraChatButton != null) host.cameraChatButton.isEnabled = !busyNow
        if (host.documentButton != null) host.documentButton.isEnabled = !busyNow
        host.voiceCoordinator.paintVoiceControls(
            host.voiceUiStatus,
            host.chatPanel,
            host.speaking || host.lastAssistantReply.isNotEmpty(),
        )

        val recording = host.voiceCoordinator.recordingActive()
        val playback = host.voiceCoordinator.playbackActive()
        val transcribing = host.voiceCoordinator.isTranscribing()
        val importing = host.modelImportCoordinator.isImporting()
        val importingAttachment = host.attachmentCoordinator != null && host.attachmentCoordinator.isImporting()
        val canCompact =
            !busyNow &&
                !host.speaking &&
                !recording &&
                !playback &&
                !importing &&
                !importingAttachment &&
                modelReady &&
                host.settingsLoaded
        host.chatPanel.setModelState(modelReady, modelLoading, modelState.modelLabel)
        host.chatPanel.setRecipeEnvironment(
            RecipeEnvironment(
                modelReady = modelReady,
                visionReady = modelReady && !host.runtime.loadedProjectorKey().isNullOrEmpty(),
                vaultReady = RuntimePreferences(host).workspaceTreeUri().isNotBlank(),
            ),
        )
        host.chatPanel.updateControls(
            !busyNow && modelReady && host.settingsLoaded,
            host.generating ||
                host.speaking ||
                recording ||
                playback ||
                transcribing ||
                importing ||
                importingAttachment,
            !busyNow || host.generating || transcribing || importingAttachment,
            canCompact,
        )

        if (host.modelImportSection != null) {
            val description = host.currentChatStatus().toString()
            val errorPrefixes = listOf(
                "Model error",
                "Import failed",
                host.getString(R.string.status_import_failed, "").trimEnd(' ', ':'),
                host.getString(R.string.status_storage_model_open_failed, "").trimEnd(' ', ':'),
                host.getString(R.string.model_status_failed),
            ).filter { it.isNotEmpty() }
            val isImportError = errorPrefixes.any { description.startsWith(it, ignoreCase = true) }
            host.modelImportSection.paintModelManager(
                if (host.settingsLoaded) {
                    host.inferenceSettings.summary()
                } else {
                    host.getString(R.string.inference_settings_loading)
                },
                modelState.modelLabel,
                modelState.projectorLabel,
                busyNow,
                modelReady,
                isImportError,
                modelLoading,
                modelUnloading,
                modelState.snapshot,
                modelState.activeModelKey,
            )
        }
        host.recipeActions.flushPending()
    }

    fun syncInlineSettingsFields() {
        if (host.inferenceSettingsSection != null) host.inferenceSettingsSection.syncFields()
        host.imageSettingsSection?.syncFields()
        if (host.searchSettingsSection != null) host.searchSettingsSection.syncFields()
        if (host.integrationsSettingsSection != null) host.integrationsSettingsSection.syncFields()
        if (host.workspaceSettingsSection != null) host.workspaceSettingsSection.refreshStatus()
        if (host.externalToolsSection != null) host.externalToolsSection.refreshStatus()
        reflexSettingsSection?.refresh()
    }

    fun syncBackgroundControls() {
        if (host.backgroundSettingsSection != null) host.backgroundSettingsSection.syncControls()
        if (host.integrationsSettingsSection != null) host.integrationsSettingsSection.syncControls()
        if (host.workspaceSettingsSection != null) host.workspaceSettingsSection.refreshStatus()
        if (host.externalToolsSection != null) host.externalToolsSection.refreshStatus()
    }

    fun showInferenceSettings() {
        if (host.isBusy() || !host.settingsLoaded) return
        setSettingsOpen(true)
        host.settingsNavigation?.showSection(host.getString(R.string.inference_heading))
        syncInlineSettingsFields()
    }

    fun showSearchSettings() {
        setSettingsOpen(true)
        host.settingsNavigation?.showSection(host.getString(R.string.search_heading))
        syncInlineSettingsFields()
        if (host.searchSettingsSection != null) host.searchSettingsSection.focusEndpointField()
    }
}
