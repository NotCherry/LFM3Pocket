package com.notcherry.lfm3pocket

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/** Repair tap from a starter row: Settings, or the vault picker in chat. */
private fun runRepair(
    repair: RecipeRepair,
    onOpenSettings: () -> Unit,
    onOpenRecipe: (StarterRecipe) -> Unit,
) {
    when (repair) {
        RecipeRepair.OPEN_SETTINGS -> onOpenSettings()
        // The vault picker lives in MainActivity; the recipe intent
        // lands there and its pending flush runs the repair.
        RecipeRepair.CHOOSE_VAULT ->
            onOpenRecipe(StarterRecipes.byId("ask_vault") ?: StarterRecipes.all.first())
    }
}

@Suppress("LongParameterList", "CyclomaticComplexMethod", "LongMethod") // Host callbacks + tab routing table.
@Composable
internal fun PocketNavigation(
    onOpenChat: () -> Unit,
    onNewChat: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenReflexes: () -> Unit,
    onOpenRecipe: (StarterRecipe) -> Unit,
    requestedDestination: String?,
    onDestinationConsumed: () -> Unit,
) {
    val context = LocalContext.current
    // One skeleton, one route state. The tab host is a plain state
    // machine, not a NavController back stack: the previous
    // popUpTo(start) { saveState = true } + restoreState routing made
    // the Tasks tab depend on saved back-stack state, and on the POCO
    // audit (2026-12-19) tapping Tasks from Home and from Chat did not
    // change the screen. A route variable cannot get stuck that way:
    // every tab tap sets the route, every route renders exactly one
    // screen, and Back from any tab returns Home.
    var route by rememberSaveable { mutableStateOf(NavRoutes.HOME) }

    // A tab tap in another activity arrives as an intent extra; the
    // host forwards it here once, then clears it so a recreate does
    // not yank the user back to that tab.
    LaunchedEffect(requestedDestination) {
        val destination = requestedDestination ?: return@LaunchedEffect
        route = destination
        onDestinationConsumed()
    }

    BackHandler(enabled = route != NavRoutes.HOME) { route = NavRoutes.HOME }

    val activeTab = when (route) {
        NavRoutes.TASKS -> NavTab.TASKS
        NavRoutes.DICTATION -> NavTab.VOICE
        else -> NavTab.CHAT
    }
    val onRepair: (RecipeRepair) -> Unit =
        { repair -> runRepair(repair, onOpenSettings, onOpenRecipe) }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            when (route) {
                NavRoutes.TASKS ->
                    StillwaterTasks(onRecipe = onOpenRecipe, onRepair = onRepair)
                NavRoutes.DICTATION ->
                    com.notcherry.lfm3pocket.dictation.DictationScreen(
                        onBackToHome = { route = NavRoutes.HOME },
                    )
                NavRoutes.ABOUT ->
                    StillwaterAbout(
                        onBack = { route = NavRoutes.HOME },
                        onStartTask = { route = NavRoutes.TASKS },
                    )
                else ->
                    StillwaterHome(
                        onOpenChat = onOpenChat,
                        onNewChat = onNewChat,
                        onOpenSettings = onOpenSettings,
                        onOpenReflexes = onOpenReflexes,
                        onRecipe = onOpenRecipe,
                        onRepair = onRepair,
                        onAbout = { route = NavRoutes.ABOUT },
                    )
            }
        }
        TextBottomNavigation(
            active = activeTab,
            packageName = context.packageName,
            onSelect = { tab ->
                when (tab) {
                    NavTab.CHAT -> route = NavRoutes.HOME
                    NavTab.TASKS -> route = NavRoutes.TASKS
                    NavTab.HISTORY -> onOpenHistory()
                    NavTab.VOICE -> route = NavRoutes.DICTATION
                    NavTab.SETTINGS -> onOpenSettings()
                }
            },
        )
    }
}

/**
 * Tasks tab: every starter job as a numbered typographic list, no
 * composer, no icons. Availability is read from the same stores Home
 * uses; a saved (not yet loaded) model counts as ready because
 * MainActivity loads it before the pending recipe flushes. A missing
 * requirement is stated in the row and tapping it runs the repair.
 */
@Composable
private fun StillwaterTasks(
    onRecipe: (StarterRecipe) -> Unit,
    onRepair: (RecipeRepair) -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val app = context.applicationContext as? Lfm3PocketApplication
    val runtime = app?.modelRuntime()
    var environment by remember { mutableStateOf(RecipeEnvironment(false, false, false)) }

    fun refreshEnvironment() {
        val prefs = context.getSharedPreferences(RuntimePreferences.FILE, Context.MODE_PRIVATE)
        val snap = ModelLibraryStore(prefs).snapshot()
        val loaded = runtime != null && runtime.handle() != 0L && !runtime.isUnloading
        val saved = snap.defaultModel()
        environment = RecipeEnvironment(
            modelReady = loaded || saved != null,
            visionReady = (loaded && !runtime?.loadedProjectorKey().isNullOrEmpty()) ||
                (saved != null && snap.resolveEffectiveProjector(saved) != null),
            vaultReady = RuntimePreferences(context).workspaceTreeUri().isNotBlank(),
        )
    }

    DisposableEffect(lifecycleOwner, context) {
        refreshEnvironment()
        val modelStateListener = Runnable { refreshEnvironment() }
        runtime?.addModelStateListener(modelStateListener)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshEnvironment()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            runtime?.removeModelStateListener(modelStateListener)
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(atlas.surface)
            .statusBarsPadding()
            .semantics { testTagsAsResourceId = true }
            .padding(horizontal = space.screen, vertical = space.space5)
            .verticalScroll(rememberScrollState()),
    ) {
        Text(stringResource(R.string.nav_tasks), style = type.label, color = atlas.inkMuted)
        Spacer(Modifier.height(space.space4))
        Text(stringResource(R.string.tasks_heading), style = type.headline, color = atlas.ink)
        Spacer(Modifier.height(space.space2))
        Text(stringResource(R.string.tasks_subtitle), style = type.body, color = atlas.inkSoft)
        Spacer(Modifier.height(space.space6))
        StarterTaskList(
            recipes = StarterRecipes.all,
            environment = environment,
            packageName = context.packageName,
            onRecipe = onRecipe,
            onRepair = onRepair,
        )
    }
}

@Composable
private fun StillwaterAbout(onBack: () -> Unit, onStartTask: () -> Unit) {
    val context = LocalContext.current
    // Version comes from build metadata (the installed package), never a
    // hardcoded string; untagged local builds derive it from the nearest
    // release tag in gradle/hanami-version.gradle.
    val versionName = remember(context) {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
                ?: ReleaseVersion.untagged().versionName
        } catch (_: Throwable) {
            ReleaseVersion.untagged().versionName
        }
    }
    AboutContent(
        versionName = versionName,
        onBack = onBack,
        onStartTask = onStartTask,
        onFeedback = {
            val activity = context as? android.app.Activity
            if (activity != null) {
                val prefs = context.getSharedPreferences(
                    RuntimePreferences.FILE,
                    Context.MODE_PRIVATE,
                )
                val modelPath = prefs.getString("model", "").orEmpty()
                val info = CrashLogSettingsSection.collectDeviceInfo(
                    activity,
                    modelPath,
                    false,
                    null,
                )
                CrashLogSettingsSection.showGitHubIssueChooser(activity, info, null)
            }
        },
    )
}

/**
 * Batch 6 (audit panel 9): About is three statements — privacy,
 * protected actions, Reflexes — not a wall of text. One gold action:
 * start a task. Feedback stays as a quiet link at the bottom. The
 * version line is muted mono; gold means the primary action only.
 */
@Composable
internal fun AboutContent(
    versionName: String,
    onBack: () -> Unit,
    onStartTask: () -> Unit,
    onFeedback: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(atlas.surface)
            .systemBarsPadding()
            .semantics { testTagsAsResourceId = true }
            .padding(horizontal = space.screen, vertical = space.space4),
    ) {
        TextButton(
            onClick = onBack,
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = space.space2),
            modifier = Modifier.minimumInteractiveComponentSize(),
            colors = StillwaterControls.textButtonColors(),
        ) {
            Text(stringResource(R.string.back_to_home), style = type.body)
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            Spacer(Modifier.height(space.space4))
            Text(stringResource(R.string.app_name), style = type.display, color = atlas.ink)
            Spacer(Modifier.height(space.space2))
            Text(
                stringResource(R.string.about_version_format, versionName),
                style = type.mono,
                color = atlas.inkMuted,
            )
            Spacer(Modifier.height(space.space6))
            AboutStatement(
                titleRes = R.string.about_section_privacy_title,
                bodyRes = R.string.about_section_privacy_body,
            )
            AboutStatement(
                titleRes = R.string.about_section_actions_title,
                bodyRes = R.string.about_section_actions_body,
            )
            AboutStatement(
                titleRes = R.string.about_section_reflexes_title,
                bodyRes = R.string.about_section_reflexes_body,
            )
            AboutFooter(
                packageName = context.packageName,
                onStartTask = onStartTask,
                onFeedback = onFeedback,
            )
        }
    }
}

/** One gold starter-task action; feedback is a quiet link below it. */
@Composable
private fun AboutFooter(
    packageName: String,
    onStartTask: () -> Unit,
    onFeedback: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Spacer(Modifier.height(space.space4))
    Button(
        onClick = onStartTask,
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .heightIn(min = 56.dp)
            .testTag("$packageName:id/about_start_task"),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
        colors = StillwaterControls.buttonColors(),
    ) {
        Text(
            stringResource(R.string.about_start_task),
            style = type.body.copy(color = atlas.candleInk),
        )
    }
    Spacer(Modifier.height(space.space4))
    TextButton(
        onClick = onFeedback,
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize(),
        colors = StillwaterControls.textButtonColors(),
    ) {
        Text(
            stringResource(R.string.about_feedback_action),
            style = type.bodySmall,
            color = atlas.inkSoft,
        )
    }
    Spacer(Modifier.height(space.space6))
}

@Composable
private fun AboutStatement(titleRes: Int, bodyRes: Int) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    HorizontalDivider(color = atlas.border, thickness = 1.dp)
    Spacer(Modifier.height(space.space5))
    Text(stringResource(titleRes), style = type.label, color = atlas.inkMuted)
    Spacer(Modifier.height(space.space2))
    Text(stringResource(bodyRes), style = type.title, color = atlas.ink)
    Spacer(Modifier.height(space.space5))
}

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod") // Host callbacks + desk state.
@Composable
private fun StillwaterHome(
    onOpenChat: () -> Unit,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenReflexes: () -> Unit,
    onRecipe: (StarterRecipe) -> Unit,
    onRepair: (RecipeRepair) -> Unit,
    onAbout: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val app = context.applicationContext as? Lfm3PocketApplication
    val runtime = app?.modelRuntime()
    var modelName by remember { mutableStateOf("") }
    var hasProjector by remember { mutableStateOf(false) }
    var hasConversation by remember { mutableStateOf(false) }
    var vaultReady by remember { mutableStateOf(false) }
    var reflexCandidate by remember { mutableStateOf<ReflexPolicy?>(null) }
    var isModelLoaded by remember { mutableStateOf(false) }
    var isModelLoading by remember { mutableStateOf(false) }
    var librarySnapshot by remember {
        mutableStateOf(
            ModelLibraryStore.Snapshot(
                emptyList(),
                emptyList(),
                "",
                ModelLibraryStore.StartupDefaultMode.PINNED,
            ),
        )
    }

    fun refreshModel() {
        val prefs = context.getSharedPreferences(RuntimePreferences.FILE, Context.MODE_PRIVATE)
        val snap = ModelLibraryStore(prefs).snapshot()
        librarySnapshot = snap
        val loadedNow = runtime != null && runtime.handle() != 0L && !runtime.isUnloading
        isModelLoaded = loadedNow
        isModelLoading = runtime != null && runtime.isLoading
        val activeKey = runtime?.loadedModelKey().orEmpty()
        val activeSaved = if (activeKey.isNotEmpty()) snap.findModelByPathOrUri(activeKey) else null
        val displaySaved = activeSaved ?: snap.defaultModel()
        val storedName = prefs.getString("model_name", "").orEmpty()
        val storedPath = prefs.getString("model", "").orEmpty()
        modelName = when {
            loadedNow && runtime?.loadedModelName().orEmpty().isNotBlank() ->
                runtime?.loadedModelName().orEmpty()
            displaySaved != null -> displaySaved.displayName
            storedName.isNotBlank() -> storedName
            storedPath.isNotBlank() -> java.io.File(storedPath).name
            else -> ""
        }
        hasProjector = when {
            loadedNow -> !runtime?.loadedProjectorKey().isNullOrEmpty()
            displaySaved != null -> snap.resolveEffectiveProjector(displaySaved) != null
            else -> prefs.getString("projector_name", "").orEmpty().isNotBlank()
        }
        hasConversation = prefs.getString("history_conversation_id", "").orEmpty().isNotBlank()
        vaultReady = RuntimePreferences(context).workspaceTreeUri().isNotBlank()
        // A candidate surfaces on Home (batch 6). Compiling writes prefs,
        // so only refresh when the traces say a candidate is ready and
        // none is stored yet; the common no-candidate resume stays read-only.
        val store = app?.reflexStore()
        reflexCandidate = store?.policies()?.firstOrNull { it.state == ReflexState.CANDIDATE }
            ?: store?.takeIf { it.progress().candidateReady }
                ?.refreshCandidates(System.currentTimeMillis())
                ?.firstOrNull { it.state == ReflexState.CANDIDATE }
    }

    DisposableEffect(lifecycleOwner, context) {
        refreshModel()
        // #534: the startup preload finishes with no Ui viewer attached
        // (MainActivity is not created yet), so nothing repainted Home and
        // the status stayed on "loading" until ON_RESUME. Follow runtime
        // model-state changes for as long as Home is composed.
        val modelStateListener = Runnable { refreshModel() }
        runtime?.addModelStateListener(modelStateListener)
        if (app != null && librarySnapshot.models.isEmpty()) {
            app.toolIoExecutor().execute {
                try {
                    val prefs = context.getSharedPreferences(RuntimePreferences.FILE, Context.MODE_PRIVATE)
                    val reconciled = ModelLibraryStore(prefs).reconcile(app.externalModels())
                    if (reconciled.models.isNotEmpty()) {
                        val activity = context as? android.app.Activity
                        if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
                            activity.runOnUiThread {
                                if (!activity.isFinishing && !activity.isDestroyed) refreshModel()
                            }
                        }
                    }
                } catch (_: Throwable) {
                    // Best-effort library reconciliation must not crash the host or lock UI.
                }
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshModel()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            runtime?.removeModelStateListener(modelStateListener)
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // One-tap download lives on Home now: when it completes here, load
    // the model and repaint the desk instead of waiting for a resume.
    LaunchedEffect(Unit) {
        RecommendedModelDownloadTask.state.collect { state ->
            if (state is RecommendedDownloadState.Completed) {
                RecommendedModelDownloadTask.clearTerminalState()
                runtime?.loadSavedModelAsync(state.modelId) { refreshModel() }
                refreshModel()
            }
        }
    }

    val hasModel = modelName.isNotBlank()
    val statusText = when {
        isModelLoading -> stringResource(R.string.loading_short)
        isModelLoaded && hasProjector -> stringResource(R.string.home_status_ready_vision_voice)
        isModelLoaded -> stringResource(R.string.home_status_ready)
        hasModel -> stringResource(R.string.home_status_saved)
        else -> stringResource(R.string.home_no_model_title)
    }
    Column(
        Modifier
            .fillMaxSize()
            .background(atlas.surface)
            .statusBarsPadding()
            .semantics { testTagsAsResourceId = true }
            .padding(horizontal = space.screen, vertical = space.space5)
            .verticalScroll(rememberScrollState()),
    ) {
        Text(
            stringResource(R.string.home_eyebrow),
            style = type.label,
            color = atlas.inkMuted,
        )
        Spacer(Modifier.height(space.space4))
        Text(stringResource(R.string.app_name), style = type.display, color = atlas.ink)
        Spacer(Modifier.height(space.space4))
        Text(
            stringResource(R.string.home_tagline),
            style = type.body,
            color = atlas.inkSoft,
        )
        Spacer(Modifier.height(space.space6))
        // Status once, in one quiet line.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(7.dp)
                    .background(
                        when {
                            isModelLoaded -> atlas.ok
                            isModelLoading -> atlas.warn
                            else -> atlas.inkMuted
                        },
                        CircleShape,
                    ),
            )
            Spacer(Modifier.width(space.space2))
            Text(statusText, style = type.bodySmall, color = atlas.inkMuted)
        }
        Spacer(Modifier.height(space.space6))
        if (hasModel) {
            Button(
                onClick = onOpenChat,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 56.dp)
                    .testTag("${context.packageName}:id/open_chat"),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
                colors = StillwaterControls.buttonColors(),
            ) {
                Text(
                    stringResource(
                        if (hasConversation) R.string.home_continue_conversation else R.string.open_chat,
                    ),
                    style = type.body.copy(color = atlas.candleInk),
                )
            }
            TextButton(
                onClick = onNewChat,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("${context.packageName}:id/home_new_chat"),
                colors = StillwaterControls.textButtonColors(),
            ) {
                Text(stringResource(R.string.new_chat), style = type.body, color = atlas.inkSoft)
            }
        } else {
            // No model yet: the download is the primary action on Home,
            // not buried in Settings.
            RecommendedModelCard(
                packageName = context.packageName,
                onOpenSettings = onOpenSettings,
            )
        }
        reflexCandidate?.let { candidate ->
            Spacer(Modifier.height(space.space6))
            ReflexCandidateCard(
                support = candidate.support,
                accuracyPercent = (candidate.heldOutAccuracy * 100).toInt(),
                packageName = context.packageName,
                onReview = onOpenReflexes,
            )
        }
        Spacer(Modifier.height(space.space6))
        Text(
            stringResource(R.string.recipe_heading),
            style = type.label,
            color = atlas.inkMuted,
        )
        Spacer(Modifier.height(space.space2))
        StarterTaskList(
            recipes = StarterRecipes.all.take(3),
            environment = RecipeEnvironment(
                modelReady = hasModel,
                visionReady = hasModel && hasProjector,
                vaultReady = vaultReady,
            ),
            packageName = context.packageName,
            onRecipe = onRecipe,
            onRepair = onRepair,
        )
        if (hasModel) {
            Spacer(Modifier.height(space.space4))
            // Quiet model row: name only, tap to switch. File names and
            // projector details live in Settings, not on the desk.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button) {
                        val activity = context as? android.app.Activity
                        if (activity != null && librarySnapshot.models.isNotEmpty()) {
                            ModelQuickSwitcherDialog.showModelSwitcher(
                                activity,
                                librarySnapshot,
                                runtime?.loadedModelKey().orEmpty(),
                                isModelLoading || runtime?.isUnloading == true ||
                                    runtime?.isGenerating == true,
                                object : ModelQuickSwitcherDialog.SwitcherCallbacks {
                                    override fun onLoadModel(modelId: String) {
                                        runtime?.loadSavedModelAsync(modelId) { refreshModel() }
                                    }

                                    override fun onSetDefaultModel(modelId: String) {
                                        val prefs = context.getSharedPreferences(
                                            RuntimePreferences.FILE,
                                            Context.MODE_PRIVATE,
                                        )
                                        ModelLibraryStore(prefs).setDefaultModel(modelId)
                                        refreshModel()
                                    }

                                    override fun onManageModels() {
                                        onOpenSettings()
                                    }
                                },
                            )
                        } else {
                            onOpenSettings()
                        }
                    }
                    .semantics { contentDescription = modelName }
                    .testTag("${context.packageName}:id/home_import_model"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    modelName,
                    style = type.bodySmall,
                    color = atlas.inkMuted,
                    modifier = Modifier.weight(1f),
                )
                Text("›", style = type.body, color = atlas.inkMuted)
            }
        }
        Spacer(Modifier.height(space.space2))
        TextButton(
            onClick = onAbout,
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .testTag("${context.packageName}:id/home_about"),
            contentPadding = PaddingValues(horizontal = space.space2, vertical = space.space1),
            colors = StillwaterControls.textButtonColors(),
        ) {
            Text(
                stringResource(R.string.about_offline_mode),
                style = type.bodySmall,
                color = atlas.inkSoft,
            )
        }
    }
}
