package com.notcherry.lfm3pocket.dictation

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale

private enum class DictationViewMode {
    LIST,
    LIVE,
    DETAIL,
}

/**
 * Dedicated mobile-first Dictation & Multi-Speaker Studio screen integrated into
 * Hanami's Compose navigation (`ComposeHostActivity`).
 *
 * Observes process-scoped [DictationSessionController] so 15–60 minute recordings,
 * microphone foreground service notifications, DB commits, and exports survive
 * configuration changes, screen lock, and leaving this screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DictationScreen(
    onBackToHome: () -> Unit,
) {
    val context = LocalContext.current
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing

    val controller = remember(context) { DictationSessionController.get(context) }
    val state by controller.state.collectAsState()
    val player = remember { DictationAudioPlayer() }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    var mode by remember {
        mutableStateOf(if (state.isRecording) DictationViewMode.LIVE else DictationViewMode.LIST)
    }
    var activeSheet by remember { mutableStateOf<DictationSheetType?>(null) }
    var showAsrSheet by remember { mutableStateOf(false) }
    var permissionNotice by remember { mutableStateOf<String?>(null) }
    var showRecordingExitDialog by remember { mutableStateOf(false) }
    var deleteConfirmSessionId by remember { mutableStateOf<String?>(null) }

    DisposableEffect(controller) {
        controller.bindDownloadCallbacks()
        onDispose { controller.unbindDownloadCallbacks() }
    }

    // Playback & navigation state
    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var selectedSpeakerId by remember { mutableStateOf<String?>(null) }
    var searchVisible by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            permissionNotice = null
            controller.startRecording()
        } else {
            permissionNotice = context.getString(R.string.dictation_mic_permission_needed)
        }
    }

    fun requestStartRecording() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            permissionNotice = null
            controller.startRecording()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun handleBackAction() {
        when (mode) {
            DictationViewMode.DETAIL -> {
                player.pause()
                isPlaying = false
                mode = DictationViewMode.LIST
            }
            DictationViewMode.LIVE -> {
                if (state.isRecording) {
                    showRecordingExitDialog = true
                } else {
                    mode = DictationViewMode.LIST
                }
            }
            DictationViewMode.LIST -> onBackToHome()
        }
    }

    BackHandler(enabled = mode != DictationViewMode.LIST) {
        handleBackAction()
    }

    DisposableEffect(controller) {
        controller.refreshSessions()
        onDispose {
            // Only release the local UI MediaPlayer; never stop active recording or shut down IO!
            player.close()
        }
    }

    LaunchedEffect(isPlaying, state.activeBundle) {
        while (isPlaying) {
            positionMs = player.currentPositionMs()
            if (!player.isPlaying()) {
                isPlaying = false
            }
            delay(100L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(atlas.surface)
            .systemBarsPadding()
            .semantics { testTagsAsResourceId = true },
    ) {
        // Top App Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = space.space3, vertical = space.space2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(
                onClick = { handleBackAction() },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("${context.packageName}:id/dictation_back"),
                colors = StillwaterControls.textButtonColors(),
            ) {
                Text(
                    text = if (mode == DictationViewMode.LIST) {
                        stringResource(R.string.dictation_back)
                    } else {
                        stringResource(R.string.dictation_list_back)
                    },
                    style = type.bodySmall,
                    color = atlas.inkSoft,
                )
            }

            Text(
                text = when (mode) {
                    DictationViewMode.LIST -> stringResource(R.string.dictation_title)
                    DictationViewMode.LIVE -> stringResource(R.string.dictation_live_title)
                    DictationViewMode.DETAIL -> state.activeBundle?.session?.title
                        ?: stringResource(R.string.dictation_title)
                },
                style = type.title,
                color = atlas.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = space.space2),
            )

            if (mode == DictationViewMode.LIST) {
                TextButton(
                    onClick = { showAsrSheet = true },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("${context.packageName}:id/dictation_asr_button"),
                    colors = StillwaterControls.textButtonColors(),
                ) {
                    Text(
                        stringResource(R.string.dictation_asr_button),
                        style = type.bodySmall,
                        color = atlas.accent,
                    )
                }
            } else if (mode == DictationViewMode.DETAIL && state.activeBundle != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = { activeSheet = DictationSheetType.SPEAKERS },
                        modifier = Modifier.minimumInteractiveComponentSize(),
                        colors = StillwaterControls.textButtonColors(),
                    ) {
                        Text(
                            stringResource(R.string.dictation_speakers_button),
                            style = type.bodySmall,
                            color = atlas.accent,
                        )
                    }
                    TextButton(
                        onClick = { deleteConfirmSessionId = state.activeBundle?.session?.id },
                        modifier = Modifier.minimumInteractiveComponentSize(),
                        colors = StillwaterControls.textButtonColors(),
                    ) {
                        Text(
                            stringResource(R.string.dictation_delete_button),
                            style = type.bodySmall,
                            color = atlas.danger,
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)

        // Status / permission banners
        val banner = permissionNotice ?: state.statusMessage
        banner?.let { msg ->
            Text(
                text = msg,
                style = type.bodySmall,
                color = atlas.accent,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(atlas.surfaceRaised)
                    .padding(horizontal = space.space4, vertical = space.space2),
            )
        }

        when (mode) {
            DictationViewMode.LIST -> {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = space.space4, vertical = space.space3),
                ) {
                    val audioImportLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.OpenDocument(),
                    ) { uri ->
                        if (uri != null) {
                            controller.importAudioFile(uri) {
                                mainHandler.post {
                                    positionMs = 0L
                                    isPlaying = false
                                    selectedSpeakerId = null
                                    mode = DictationViewMode.DETAIL
                                }
                            }
                        }
                    }

                    Button(
                        onClick = { mode = DictationViewMode.LIVE },
                        enabled = !state.isImporting && !state.isSaving,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("${context.packageName}:id/dictation_new_record"),
                        shape = MaterialTheme.shapes.medium,
                        colors = StillwaterControls.buttonColors(),
                    ) {
                        Text(
                            text = if (state.isRecording) {
                                stringResource(R.string.dictation_resume_active_recording)
                            } else {
                                stringResource(R.string.dictation_new_recording)
                            },
                            style = type.body,
                        )
                    }
                    Spacer(Modifier.height(space.space2))
                    OutlinedButton(
                        onClick = {
                            if (state.isImporting) {
                                controller.cancelImport()
                            } else {
                                audioImportLauncher.launch(arrayOf("audio/*"))
                            }
                        },
                        enabled = state.isImporting || (!state.isSaving && !state.isRecording),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("${context.packageName}:id/dictation_import_audio"),
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, if (state.isImporting) atlas.danger else atlas.borderStrong),
                        colors = StillwaterControls.outlinedColors(),
                    ) {
                        Text(
                            text = if (state.isImporting) {
                                stringResource(R.string.dictation_import_cancel)
                            } else {
                                stringResource(R.string.dictation_import_audio)
                            },
                            style = type.body,
                            color = if (state.isImporting) atlas.danger else atlas.ink,
                        )
                    }
                    Spacer(Modifier.height(space.space3))

                    if (state.sessions.isEmpty()) {
                        Box(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.dictation_empty_sessions),
                                style = type.body,
                                color = atlas.inkMuted,
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(space.space2),
                        ) {
                            items(state.sessions, key = { it.id }) { session ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
                                        .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                                        .clickable {
                                            controller.refreshSessions(openSessionId = session.id) {
                                                mainHandler.post {
                                                    positionMs = 0L
                                                    isPlaying = false
                                                    selectedSpeakerId = null
                                                    mode = DictationViewMode.DETAIL
                                                }
                                            }
                                        }
                                        .padding(space.space3),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = session.title,
                                            style = type.body,
                                            color = atlas.ink,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.width(space.space2))
                                        Text(
                                            text = TranscriptExporter.formatMmSs(session.durationMs),
                                            style = type.mono,
                                            color = atlas.accent,
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = when (session.languageHint) {
                                            "audio" -> stringResource(R.string.dictation_status_audio_only)
                                            "multi", "eu-25" -> stringResource(R.string.dictation_status_multilingual)
                                            else -> "${session.languageHint.uppercase(Locale.US)} • ${session.status}"
                                        },
                                        style = type.bodySmall,
                                        color = atlas.inkMuted,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            DictationViewMode.LIVE -> {
                val liveListState = rememberLazyListState()
                val committedCount = state.liveSnapshot.committedTurns.size
                val hasTentative = state.liveSnapshot.tentativeTurn != null
                LaunchedEffect(committedCount, hasTentative) {
                    val total = committedCount + if (hasTentative) 1 else 0
                    if (total > 0) {
                        liveListState.animateScrollToItem(total - 1)
                    }
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = space.space4, vertical = space.space3),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = TranscriptExporter.formatMmSs(state.liveElapsedMs),
                        style = type.title,
                        color = atlas.ink,
                    )
                    Spacer(Modifier.height(space.space1))
                    Text(
                        text = if (state.liveSpeechActive) {
                            stringResource(R.string.dictation_vad_speech)
                        } else {
                            stringResource(R.string.dictation_vad_idle)
                        },
                        style = type.bodySmall,
                        color = if (state.liveSpeechActive) atlas.ok else atlas.inkMuted,
                    )
                    Spacer(Modifier.height(space.space2))

                    val activeColor = atlas.accent
                    val idleColor = atlas.border
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(72.dp)
                            .background(atlas.codeBg, MaterialTheme.shapes.medium)
                            .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                            .padding(space.space2),
                    ) {
                        val bars = state.liveBars
                        val barW = size.width / bars.size.coerceAtLeast(1)
                        bars.forEachIndexed { i, v ->
                            val barH = (v * size.height).coerceAtLeast(4f)
                            val top = (size.height - barH) / 2f
                            drawRect(
                                color = if (v > 0.22f) activeColor else idleColor,
                                topLeft = Offset(i * barW + 1f, top),
                                size = Size((barW - 2f).coerceAtLeast(2f), barH),
                            )
                        }
                    }

                    Spacer(Modifier.height(space.space2))

                    // Live Captions toggle + Language pills (wrapped in FlowRow for fontScale = 2.0)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(space.space2),
                        verticalArrangement = Arrangement.spacedBy(space.space1),
                    ) {
                        val captionsReady = state.asrStatus.nemotronLiveAsrReady
                        val captionsActive = captionsReady && state.liveCaptionsEnabled
                        OutlinedButton(
                            onClick = {
                                if (captionsReady) {
                                    controller.setLiveCaptionsEnabled(!state.liveCaptionsEnabled)
                                } else {
                                    showAsrSheet = true
                                }
                            },
                            enabled = !state.isRecording,
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, if (captionsActive) atlas.accent else atlas.border),
                            colors = if (captionsActive) {
                                StillwaterControls.buttonColors()
                            } else {
                                StillwaterControls.outlinedColors()
                            },
                        ) {
                            Text(
                                text = stringResource(R.string.dictation_live_captions_toggle),
                                style = type.bodySmall,
                                color = if (captionsActive) atlas.candleInk else atlas.inkSoft,
                            )
                        }
                        if (captionsActive) {
                            listOf(
                                LiveLanguageHint.AUTO to R.string.dictation_live_lang_auto,
                                LiveLanguageHint.POLISH to R.string.dictation_live_lang_pl,
                                LiveLanguageHint.ENGLISH to R.string.dictation_live_lang_en,
                            ).forEach { (hint, labelRes) ->
                                val selected = state.liveLanguage == hint
                                OutlinedButton(
                                    onClick = { controller.setLiveLanguage(hint) },
                                    enabled = !state.isRecording,
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, if (selected) atlas.accent else atlas.border),
                                    colors = StillwaterControls.outlinedColors(),
                                ) {
                                    Text(
                                        text = stringResource(labelRes),
                                        style = type.bodySmall,
                                        color = if (selected) atlas.accent else atlas.inkSoft,
                                    )
                                }
                            }
                        }
                    }

                    // Live status notices (thermal, OOM, runtime error) mapped to localized strings
                    val liveNoticeRes = when (state.liveSnapshot.notice) {
                        LiveNotice.THERMAL_THROTTLED -> R.string.dictation_live_thermal_throttled
                        LiveNotice.THERMAL_PAUSED -> R.string.dictation_live_thermal_paused
                        LiveNotice.OUT_OF_MEMORY -> R.string.dictation_live_oom_notice
                        LiveNotice.RUNTIME_ERROR -> R.string.dictation_live_error_notice
                        LiveNotice.NONE -> when (state.liveSnapshot.thermalMode) {
                            ThermalExecutionMode.THROTTLED -> R.string.dictation_live_thermal_throttled
                            ThermalExecutionMode.RECORD_ONLY -> R.string.dictation_live_thermal_paused
                            ThermalExecutionMode.NORMAL -> null
                        }
                    }
                    if (liveNoticeRes != null) {
                        Spacer(Modifier.height(space.space1))
                        Text(
                            text = stringResource(liveNoticeRes),
                            style = type.bodySmall,
                            color = if (state.liveSnapshot.notice == LiveNotice.THERMAL_THROTTLED ||
                                state.liveSnapshot.thermalMode == ThermalExecutionMode.THROTTLED
                            ) {
                                atlas.warn
                            } else {
                                atlas.danger
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Spacer(Modifier.height(space.space2))

                    // Live Scrolling Diarized Captions Pane
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .background(atlas.surfaceRaised, MaterialTheme.shapes.medium)
                            .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                            .padding(space.space3),
                    ) {
                        val snap = state.liveSnapshot
                        if (!state.asrStatus.nemotronLiveAsrReady) {
                            Text(
                                text = stringResource(R.string.dictation_live_install_hint),
                                style = type.bodySmall,
                                color = atlas.inkMuted,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .clickable { showAsrSheet = true },
                            )
                        } else if (!snap.hasText) {
                            Text(
                                text = stringResource(R.string.dictation_live_waiting_speech),
                                style = type.bodySmall,
                                color = atlas.inkMuted,
                                modifier = Modifier.align(Alignment.Center),
                            )
                        } else {
                            val speakerOrder = remember(snap.committedTurns, snap.tentativeTurn) {
                                val ids = LinkedHashSet<String>()
                                snap.committedTurns.forEach { ids.add(it.speakerId) }
                                snap.tentativeTurn?.let { ids.add(it.speakerId) }
                                ids.mapIndexed { idx, id -> id to idx }.toMap()
                            }
                            LazyColumn(
                                state = liveListState,
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(space.space2),
                            ) {
                                items(
                                    items = snap.committedTurns,
                                    key = { "${it.speakerId}_${it.startMs}_${it.endMs}" },
                                ) { turn ->
                                    val idx = speakerOrder[turn.speakerId] ?: 0
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(atlas.surface, MaterialTheme.shapes.small)
                                            .border(1.dp, atlas.borderSubtle, MaterialTheme.shapes.small)
                                            .padding(space.space2),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(space.space1),
                                        ) {
                                            Box(
                                                Modifier
                                                    .size(8.dp)
                                                    .background(speakerAccentColor(idx), CircleShape),
                                            )
                                            Text(
                                                text = stringResource(R.string.dictation_default_speaker_name, idx + 1),
                                                style = type.label,
                                                color = speakerAccentColor(idx),
                                            )
                                            Text(
                                                text = TranscriptExporter.formatMmSs(turn.startMs),
                                                style = type.mono,
                                                color = atlas.inkMuted,
                                            )
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = turn.text,
                                            style = type.body,
                                            color = atlas.ink,
                                        )
                                    }
                                }
                                snap.tentativeTurn?.let { tent ->
                                    item(key = "tentative_tail") {
                                        val idx = speakerOrder[tent.speakerId] ?: 0
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(atlas.codeBg, MaterialTheme.shapes.small)
                                                .border(1.dp, atlas.borderSubtle, MaterialTheme.shapes.small)
                                                .padding(space.space2),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.dictation_default_speaker_name, idx + 1),
                                                style = type.label,
                                                color = atlas.inkMuted,
                                            )
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                text = tent.text,
                                                style = type.body.copy(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic),
                                                color = atlas.inkMuted,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(space.space3))

                    if (!state.isRecording) {
                        Button(
                            onClick = { requestStartRecording() },
                            enabled = !state.isSaving,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            shape = MaterialTheme.shapes.medium,
                            border = StillwaterControls.primaryBorder(enabled = !state.isSaving),
                            colors = StillwaterControls.buttonColors(),
                        ) {
                            Text(
                                stringResource(R.string.dictation_start_recording),
                                style = type.body,
                            )
                        }
                    } else {
                        Button(
                            onClick = {
                                controller.stopAndSaveRecording {
                                    mainHandler.post {
                                        positionMs = 0L
                                        isPlaying = false
                                        selectedSpeakerId = null
                                        mode = DictationViewMode.DETAIL
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            shape = MaterialTheme.shapes.medium,
                            colors = StillwaterControls.buttonColors(),
                        ) {
                            Text(
                                stringResource(R.string.dictation_stop_and_refine),
                                style = type.body,
                            )
                        }
                    }
                }
            }

            DictationViewMode.DETAIL -> {
                val bundle = state.activeBundle
                if (bundle != null) {
                    val speakerIndexMap = remember(bundle.speakers) {
                        bundle.speakers.mapIndexed { idx, s -> s.speakerId to idx }.toMap()
                    }
                    val speakerNames = remember(bundle.speakers) { bundle.speakerNameMap() }
                    val durationMs = bundle.session.durationMs.coerceAtLeast(1L)
                    val listState = rememberLazyListState()

                    fun seekAudio(targetMs: Long) {
                        val clamped = targetMs.coerceIn(0L, durationMs)
                        val wavFile = File(bundle.session.wavPath)
                        if (wavFile.isFile) {
                            player.load(wavFile)
                            player.seekTo(clamped)
                        }
                        positionMs = clamped
                    }

                    if (bundle.isAudioOnly) {
                        Text(
                            text = stringResource(R.string.dictation_audio_only_notice),
                            style = type.bodySmall,
                            color = atlas.inkMuted,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(atlas.surfaceRaised)
                                .padding(horizontal = space.space3, vertical = space.space1),
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = space.space3, vertical = space.space1),
                        horizontalArrangement = Arrangement.spacedBy(space.space2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val transcribeEnabled = !state.isTranscribing && !state.isSaving
                        Button(
                            onClick = {
                                if (state.asrStatus.hasReadyBackend) {
                                    controller.transcribeSession(bundle.session.id)
                                } else {
                                    showAsrSheet = true
                                }
                            },
                            enabled = transcribeEnabled,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp)
                                .testTag("${context.packageName}:id/dictation_transcribe_button"),
                            shape = MaterialTheme.shapes.small,
                            border = StillwaterControls.primaryBorder(enabled = transcribeEnabled),
                            colors = StillwaterControls.buttonColors(),
                        ) {
                            Text(
                                text = when {
                                    state.isTranscribing -> stringResource(R.string.dictation_transcribing_status)
                                    !state.asrStatus.hasReadyBackend -> stringResource(R.string.dictation_transcribe_setup_button)
                                    bundle.isAudioOnly -> stringResource(R.string.dictation_transcribe_button)
                                    else -> stringResource(R.string.dictation_retranscribe_button)
                                },
                                style = type.bodySmall,
                            )
                        }
                        if (state.isTranscribing) {
                            OutlinedButton(
                                onClick = { controller.cancelTranscription() },
                                modifier = Modifier
                                    .heightIn(min = 44.dp)
                                    .testTag("${context.packageName}:id/dictation_transcribe_cancel"),
                                shape = MaterialTheme.shapes.small,
                                border = BorderStroke(1.dp, atlas.danger),
                                colors = StillwaterControls.outlinedColors(),
                            ) {
                                Text(
                                    stringResource(R.string.dictation_transcribe_cancel_button),
                                    style = type.bodySmall,
                                    color = atlas.danger,
                                )
                            }
                        } else {
                            OutlinedButton(
                                onClick = { showAsrSheet = true },
                                modifier = Modifier
                                    .heightIn(min = 44.dp)
                                    .testTag("${context.packageName}:id/dictation_asr_button"),
                                shape = MaterialTheme.shapes.small,
                                border = BorderStroke(1.dp, atlas.borderStrong),
                                colors = StillwaterControls.outlinedColors(),
                            ) {
                                Text(
                                    stringResource(R.string.dictation_asr_button),
                                    style = type.bodySmall,
                                )
                            }
                        }
                    }

                    // Compact Sticky Audio Player + Touch-Scrubbable Waveform
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = space.space3, vertical = space.space2)
                            .background(atlas.surfaceRaised, MaterialTheme.shapes.large)
                            .border(1.dp, atlas.border, MaterialTheme.shapes.large)
                            .padding(space.space3),
                    ) {
                        val playedColor = atlas.accent
                        val unplayedColor = atlas.borderStrong
                        val waveformBars = state.waveformBars
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(64.dp)
                                .background(atlas.codeBg, MaterialTheme.shapes.small)
                                .border(1.dp, atlas.borderSubtle, MaterialTheme.shapes.small)
                                .pointerInput(durationMs) {
                                    detectTapGestures { offset ->
                                        val ratio = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        seekAudio((ratio * durationMs).toLong())
                                    }
                                }
                                .pointerInput(durationMs) {
                                    detectHorizontalDragGestures { change, _ ->
                                        change.consume()
                                        val ratio = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        seekAudio((ratio * durationMs).toLong())
                                    }
                                }
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                        ) {
                            val count = waveformBars.size.coerceAtLeast(1)
                            val barW = size.width / count
                            val progress = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                            for (i in 0 until count) {
                                val barRatio = i.toFloat() / count.toFloat()
                                val barH = (waveformBars[i] * size.height).coerceAtLeast(4f)
                                val top = (size.height - barH) / 2f
                                drawRect(
                                    color = if (barRatio <= progress) playedColor else unplayedColor,
                                    topLeft = Offset(i * barW + 1f, top),
                                    size = Size((barW - 2f).coerceAtLeast(2f), barH),
                                )
                            }
                            val playheadX = progress * size.width
                            drawLine(
                                color = playedColor,
                                start = Offset(playheadX, 0f),
                                end = Offset(playheadX, size.height),
                                strokeWidth = 3f,
                            )
                        }

                        Spacer(Modifier.height(space.space2))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalArrangement = Arrangement.spacedBy(space.space1),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(space.space1),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Button(
                                    onClick = {
                                        val wavFile = File(bundle.session.wavPath)
                                        if (isPlaying) {
                                            player.pause()
                                            isPlaying = false
                                        } else if (player.load(wavFile)) {
                                            player.seekTo(positionMs)
                                            player.play()
                                            isPlaying = true
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    shape = MaterialTheme.shapes.small,
                                    colors = StillwaterControls.buttonColors(),
                                ) {
                                    Text(
                                        text = if (isPlaying) {
                                            stringResource(R.string.dictation_pause)
                                        } else {
                                            stringResource(R.string.dictation_play)
                                        },
                                        style = type.bodySmall,
                                    )
                                }
                                OutlinedButton(
                                    onClick = { seekAudio(positionMs - 5_000L) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, atlas.border),
                                    colors = StillwaterControls.outlinedColors(),
                                ) {
                                    Text("-5s", style = type.bodySmall)
                                }
                                OutlinedButton(
                                    onClick = { seekAudio(positionMs + 5_000L) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, atlas.border),
                                    colors = StillwaterControls.outlinedColors(),
                                ) {
                                    Text("+5s", style = type.bodySmall)
                                }
                                OutlinedButton(
                                    onClick = {
                                        playbackSpeed = when {
                                            playbackSpeed < 1.25f -> 1.5f
                                            playbackSpeed < 1.75f -> 2.0f
                                            else -> 1.0f
                                        }
                                        player.setSpeed(playbackSpeed)
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, atlas.border),
                                    colors = StillwaterControls.outlinedColors(),
                                ) {
                                    Text(
                                        String.format(Locale.US, "%.1fx", playbackSpeed),
                                        style = type.mono,
                                    )
                                }
                            }
                            Text(
                                text = "${TranscriptExporter.formatMmSs(positionMs)} / ${TranscriptExporter.formatMmSs(durationMs)}",
                                style = type.mono,
                                color = atlas.inkSoft,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                        }
                    }

                    // Speaker Filter Chips + Search Toggle
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = space.space3, vertical = space.space1),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(space.space1),
                        ) {
                            OutlinedButton(
                                onClick = { selectedSpeakerId = null },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                shape = CircleShape,
                                border = BorderStroke(
                                    1.dp,
                                    if (selectedSpeakerId == null) atlas.accent else atlas.border,
                                ),
                                colors = StillwaterControls.outlinedColors(),
                            ) {
                                Text(
                                    stringResource(R.string.dictation_filter_all),
                                    style = type.bodySmall,
                                    color = if (selectedSpeakerId == null) atlas.accent else atlas.inkSoft,
                                )
                            }
                            bundle.speakers.forEach { sp ->
                                val active = selectedSpeakerId == sp.speakerId
                                OutlinedButton(
                                    onClick = {
                                        selectedSpeakerId = if (active) null else sp.speakerId
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    shape = CircleShape,
                                    border = BorderStroke(
                                        1.dp,
                                        if (active) atlas.accent else atlas.border,
                                    ),
                                    colors = StillwaterControls.outlinedColors(),
                                ) {
                                    Text(
                                        sp.displayName,
                                        style = type.bodySmall,
                                        color = if (active) atlas.accent else atlas.inkSoft,
                                    )
                                }
                            }
                        }
                        TextButton(
                            onClick = { searchVisible = !searchVisible },
                            modifier = Modifier.minimumInteractiveComponentSize(),
                            colors = StillwaterControls.textButtonColors(),
                        ) {
                            Text(
                                stringResource(R.string.dictation_search_button),
                                style = type.bodySmall,
                                color = atlas.inkSoft,
                            )
                        }
                    }

                    if (state.asrStatus.hasReadyBackend && !state.asrStatus.diarizationReady && !bundle.isAudioOnly) {
                        Text(
                            text = stringResource(R.string.dictation_diarization_missing_hint),
                            style = type.bodySmall,
                            color = atlas.inkMuted,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showAsrSheet = true }
                                .padding(horizontal = space.space3, vertical = space.space1),
                        )
                    }

                    if (searchVisible) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            placeholder = {
                                Text(
                                    stringResource(R.string.dictation_search_hint),
                                    style = type.bodySmall,
                                    color = atlas.inkMuted,
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = space.space3, vertical = space.space1),
                        )
                    }

                    // Scrollable Transcript Turn List (Synced with Audio)
                    val filteredTurns = remember(bundle.turns, selectedSpeakerId, searchQuery) {
                        val q = searchQuery.trim().lowercase(Locale.US)
                        bundle.turns.filter { t ->
                            val spkOk = selectedSpeakerId == null || t.speakerId == selectedSpeakerId
                            val qOk = q.isEmpty() ||
                                t.text.lowercase(Locale.US).contains(q) ||
                                (speakerNames[t.speakerId]?.lowercase(Locale.US)?.contains(q) == true)
                            spkOk && qOk
                        }
                    }

                    val activeTurnIndex = filteredTurns.indexOfFirst {
                        positionMs in it.startMs..it.endMs
                    }
                    LaunchedEffect(activeTurnIndex) {
                        if (activeTurnIndex >= 0 && isPlaying) {
                            listState.animateScrollToItem(activeTurnIndex)
                        }
                    }

                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = space.space3),
                        verticalArrangement = Arrangement.spacedBy(space.space2),
                        contentPadding = PaddingValues(vertical = space.space2),
                    ) {
                        items(filteredTurns, key = { it.id }) { turn ->
                            val isActive = positionMs in turn.startMs..turn.endMs
                            val spkIdx = speakerIndexMap[turn.speakerId] ?: 0
                            val spkName = speakerNames[turn.speakerId] ?: turn.speakerId
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (isActive) atlas.surfaceGlow else atlas.surfaceRaised,
                                        MaterialTheme.shapes.medium,
                                    )
                                    .border(
                                        1.dp,
                                        if (isActive) atlas.accent else atlas.border,
                                        MaterialTheme.shapes.medium,
                                    )
                                    .clickable { seekAudio(turn.startMs) }
                                    .padding(space.space3),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(space.space1),
                                    ) {
                                        Box(
                                            Modifier
                                                .size(8.dp)
                                                .background(speakerAccentColor(spkIdx), CircleShape),
                                        )
                                        Text(spkName, style = type.label, color = atlas.ink)
                                        if (turn.overlapSpeakerId != null) {
                                            Text(
                                                text = stringResource(R.string.dictation_overlap_badge),
                                                style = type.bodySmall,
                                                color = atlas.warn,
                                            )
                                        }
                                    }
                                    Text(
                                        text = TranscriptExporter.formatMmSs(turn.startMs),
                                        style = type.mono,
                                        color = atlas.inkMuted,
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(turn.text, style = type.body, color = atlas.inkSoft)
                            }
                        }
                    }

                    // Sticky Mobile Action Dock (Bottom Sheets: Summarize / Agent / Export)
                    HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(atlas.surface)
                            .padding(horizontal = space.space3, vertical = space.space2),
                        horizontalArrangement = Arrangement.spacedBy(space.space2),
                        verticalArrangement = Arrangement.spacedBy(space.space1),
                    ) {
                        OutlinedButton(
                            onClick = { activeSheet = DictationSheetType.SUMMARY },
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, atlas.border),
                            colors = StillwaterControls.outlinedColors(),
                        ) {
                            Text(
                                stringResource(R.string.dictation_action_summarize),
                                style = type.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            onClick = { activeSheet = DictationSheetType.AGENT },
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, atlas.border),
                            colors = StillwaterControls.outlinedColors(),
                        ) {
                            Text(
                                stringResource(R.string.dictation_action_agent),
                                style = type.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            onClick = { activeSheet = DictationSheetType.EXPORT },
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, atlas.border),
                            colors = StillwaterControls.outlinedColors(),
                        ) {
                            Text(
                                stringResource(R.string.dictation_action_export),
                                style = type.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    // Active Bottom Sheet (all file I/O offloaded to background executor)
                    activeSheet?.let { sheet ->
                        DictationActionSheet(
                            type = sheet,
                            bundle = bundle,
                            onDismiss = { activeSheet = null },
                            onOpenInChat = { prompt ->
                                activeSheet = null
                                controller.prepareChatHandoffAsync(bundle, prompt) { intent ->
                                    mainHandler.post { context.startActivity(intent) }
                                }
                            },
                            onExportFile = { format, _, content ->
                                activeSheet = null
                                val chooser = context.getString(R.string.dictation_sheet_export_title)
                                controller.exportFileAsync(bundle, format, content, chooser) { intent ->
                                    mainHandler.post { context.startActivity(intent) }
                                }
                            },
                            onSaveSpeakerNames = { updated ->
                                activeSheet = null
                                controller.renameSpeakers(bundle.session.id, updated)
                            },
                            onMergeSpeakers = { src, dst ->
                                activeSheet = null
                                controller.mergeSpeakers(bundle.session.id, src, dst)
                            },
                            onEnrollSpeaker = { speaker ->
                                controller.enrollSpeaker(bundle.session.id, speaker)
                            },
                        )
                    }
                }
            }
        }
    }

    // Offline ASR models download & selection sheet
    if (showAsrSheet) {
        DictationAsrSheet(
            asrStatus = state.asrStatus,
            onDismiss = { showAsrSheet = false },
            onSelectEngine = { modeSelection -> controller.selectAsrEngine(modeSelection) },
            onDownloadParakeetV3 = { metered -> controller.startParakeetV3Download(metered) },
            onCancelParakeetV3 = { controller.cancelParakeetV3Download() },
            onRemoveParakeetV3 = { controller.removeParakeetV3() },
            onDownloadDiarization = { metered -> controller.startDiarizationDownload(metered) },
            onCancelDiarization = { controller.cancelDiarizationDownload() },
            onRemoveDiarization = { controller.removeDiarizationPack() },
            onDownloadNemotronLiveAsr = { metered -> controller.startNemotronLiveAsrDownload(metered) },
            onCancelNemotronLiveAsr = { controller.cancelNemotronLiveAsrDownload() },
            onRemoveNemotronLiveAsr = { controller.removeNemotronLiveAsr() },
            onDownloadNemotronLiveDiar = { metered -> controller.startNemotronLiveDiarDownload(metered) },
            onCancelNemotronLiveDiar = { controller.cancelNemotronLiveDiarDownload() },
            onRemoveNemotronLiveDiar = { controller.removeNemotronLiveDiar() },
            onDownloadTstt = { variant, metered -> controller.startTsttDownload(variant, metered) },
            onDownloadWhistle = { metered -> controller.startWhistleDownload(metered) },
            onCancelDownload = { kind -> controller.cancelDownload(kind) },
            onNotice = { msg -> permissionNotice = msg },
        )
    }

    // Back-press confirmation while recording is active
    if (showRecordingExitDialog) {
        AlertDialog(
            onDismissRequest = { showRecordingExitDialog = false },
            containerColor = atlas.surfaceOverlay,
            titleContentColor = atlas.ink,
            textContentColor = atlas.inkSoft,
            title = { Text(stringResource(R.string.dictation_leave_recording_title)) },
            text = { Text(stringResource(R.string.dictation_leave_recording_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRecordingExitDialog = false
                        controller.stopAndSaveRecording {
                            mainHandler.post { mode = DictationViewMode.DETAIL }
                        }
                    },
                ) {
                    Text(stringResource(R.string.dictation_stop_and_refine), color = atlas.accent)
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            showRecordingExitDialog = false
                            controller.discardActiveRecording {
                                mainHandler.post { mode = DictationViewMode.LIST }
                            }
                        },
                    ) {
                        Text(stringResource(R.string.dictation_discard_recording), color = atlas.danger)
                    }
                    TextButton(
                        onClick = {
                            showRecordingExitDialog = false
                            mode = DictationViewMode.LIST
                        },
                    ) {
                        Text(stringResource(R.string.dictation_keep_in_background), color = atlas.inkSoft)
                    }
                }
            },
        )
    }

    // Delete session confirmation dialog (removes SQLite rows + WAV + exports)
    deleteConfirmSessionId?.let { targetId ->
        AlertDialog(
            onDismissRequest = { deleteConfirmSessionId = null },
            containerColor = atlas.surfaceOverlay,
            titleContentColor = atlas.ink,
            textContentColor = atlas.inkSoft,
            title = { Text(stringResource(R.string.dictation_delete_confirm_title)) },
            text = { Text(stringResource(R.string.dictation_delete_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteConfirmSessionId = null
                        player.pause()
                        isPlaying = false
                        controller.deleteSession(targetId) {
                            mainHandler.post { mode = DictationViewMode.LIST }
                        }
                    },
                ) {
                    Text(stringResource(R.string.dictation_delete_button), color = atlas.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmSessionId = null }) {
                    Text(stringResource(R.string.dictation_back), color = atlas.inkSoft)
                }
            },
        )
    }
}
