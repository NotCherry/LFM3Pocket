package com.notcherry.lfm3pocket.dictation

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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

/**
 * Dedicated mobile-first Dictation & Multi-Speaker Studio screen integrated into
 * Hanami's Compose navigation (`ComposeHostActivity`).
 *
 * Observes process-scoped [DictationSessionController] so 15–60 minute recordings,
 * microphone foreground service notifications, DB commits, and exports survive
 * configuration changes, screen lock, and leaving this screen.
 */
@Suppress("LongMethod", "CyclomaticComplexMethod")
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
    val player = remember(context) { DictationAudioPlayer(context.applicationContext) }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    var mode by remember {
        mutableStateOf(if (state.isRecording) DictationViewMode.LIVE else DictationViewMode.LIST)
    }
    val activeSheetState = remember { mutableStateOf<DictationSheetType?>(null) }
    var activeSheet by activeSheetState
    var showAsrSheet by remember { mutableStateOf(false) }
    var permissionNotice by remember { mutableStateOf<String?>(null) }
    var showRecordingExitDialog by remember { mutableStateOf(false) }
    var deleteConfirmSessionId by remember { mutableStateOf<String?>(null) }

    DisposableEffect(controller) {
        controller.bindDownloadCallbacks()
        onDispose { controller.unbindDownloadCallbacks() }
    }

    // Playback & navigation state
    val isPlayingState = remember { mutableStateOf(false) }
    var isPlaying by isPlayingState
    val positionMsState = remember { mutableLongStateOf(0L) }
    var positionMs by positionMsState
    val playbackSpeedState = remember { mutableFloatStateOf(1.0f) }
    val selectedSpeakerIdState = remember { mutableStateOf<String?>(null) }
    var selectedSpeakerId by selectedSpeakerIdState
    val searchVisibleState = remember { mutableStateOf(false) }
    val searchQueryState = remember { mutableStateOf("") }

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

    fun openDetail() {
        positionMs = 0L
        isPlaying = false
        selectedSpeakerId = null
        mode = DictationViewMode.DETAIL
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
            .statusBarsPadding()
            .semantics { testTagsAsResourceId = true },
    ) {
        // Voice is a top-level tab: the list opens with the eyebrow +
        // serif hero in DictationListMode (mockup dictation panel), not
        // an old Back / Dictation / Models app bar (#567). Only the
        // pushed LIVE / DETAIL modes keep a back row, on the same 16dp
        // screen margin as every other panel — Back text starts at
        // space.screen, not space3 + button padding (81px on the POCO).
        if (mode != DictationViewMode.LIST) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = space.screen, vertical = space.space2),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(
                    onClick = { handleBackAction() },
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = space.space2),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("${context.packageName}:id/dictation_back"),
                    colors = StillwaterControls.textButtonColors(),
                ) {
                    Text(
                        text = stringResource(R.string.dictation_list_back),
                        style = type.bodySmall,
                        color = atlas.inkSoft,
                    )
                }

                Text(
                    text = when (mode) {
                        DictationViewMode.LIVE -> stringResource(R.string.dictation_live_title)
                        DictationViewMode.DETAIL -> state.activeBundle?.session?.title
                            ?: stringResource(R.string.dictation_title)
                        DictationViewMode.LIST -> stringResource(R.string.dictation_title)
                    },
                    style = type.title,
                    color = atlas.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = space.space3),
                )

                if (mode == DictationViewMode.DETAIL && state.activeBundle != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { activeSheet = DictationSheetType.SPEAKERS },
                            contentPadding = PaddingValues(horizontal = space.space2, vertical = space.space2),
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
                            contentPadding = PaddingValues(horizontal = 0.dp, vertical = space.space2),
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
        }

        // Status / permission banners
        val banner = permissionNotice ?: state.statusMessage
        banner?.let { msg ->
            Text(
                text = msg,
                style = type.bodySmall,
                color = atlas.inkSoft,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(atlas.surfaceRaised)
                    .padding(horizontal = space.screen, vertical = space.space2),
            )
        }

        when (mode) {
            DictationViewMode.LIST -> DictationListMode(
                state = state,
                controller = controller,
                mainHandler = mainHandler,
                onModeChange = { mode = it },
                onOpenDetail = { openDetail() },
                onShowModels = { showAsrSheet = true },
            )
            DictationViewMode.LIVE -> DictationLiveMode(
                state = state,
                controller = controller,
                mainHandler = mainHandler,
                onShowAsrSheet = { showAsrSheet = true },
                onRequestStartRecording = { requestStartRecording() },
                onOpenDetail = { openDetail() },
            )
            DictationViewMode.DETAIL -> DictationDetailMode(
                state = state,
                controller = controller,
                player = player,
                mainHandler = mainHandler,
                activeSheetState = activeSheetState,
                isPlayingState = isPlayingState,
                positionMsState = positionMsState,
                playbackSpeedState = playbackSpeedState,
                selectedSpeakerIdState = selectedSpeakerIdState,
                searchVisibleState = searchVisibleState,
                searchQueryState = searchQueryState,
                onShowAsrSheet = { showAsrSheet = true },
            )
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
                        player.close()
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

internal enum class DictationViewMode {
    LIST,
    LIVE,
    DETAIL,
}

