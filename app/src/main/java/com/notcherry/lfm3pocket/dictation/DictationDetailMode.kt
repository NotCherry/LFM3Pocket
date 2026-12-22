package com.notcherry.lfm3pocket.dictation

import android.os.Handler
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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.SpeechInputMode
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography
import java.io.File
import java.util.Locale

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.DictationDetailMode(
    state: DictationSessionController.UiState,
    controller: DictationSessionController,
    player: DictationAudioPlayer,
    mainHandler: Handler,
    activeSheetState: MutableState<DictationSheetType?>,
    isPlayingState: MutableState<Boolean>,
    positionMsState: MutableLongState,
    playbackSpeedState: MutableFloatState,
    selectedSpeakerIdState: MutableState<String?>,
    searchVisibleState: MutableState<Boolean>,
    searchQueryState: MutableState<String>,
    onShowAsrSheet: () -> Unit,
) {
    val context = LocalContext.current
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    var activeSheet by activeSheetState
    var isPlaying by isPlayingState
    var positionMs by positionMsState
    var playbackSpeed by playbackSpeedState
    var selectedSpeakerId by selectedSpeakerIdState
    var searchVisible by searchVisibleState
    var searchQuery by searchQueryState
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

        // Model choice sits next to Transcribe, not buried in a sheet:
        // the active model is named here and one tap changes it.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = space.space3, vertical = space.space1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val activeModelName = when {
                state.asrStatus.nemotronActive ->
                    stringResource(R.string.dictation_model_name_nemotron)
                state.asrStatus.parakeetV3Active ->
                    stringResource(R.string.dictation_model_name_parakeet)
                state.asrStatus.activeBackend == SpeechInputMode.TSTT_STT ->
                    stringResource(R.string.dictation_model_name_tstt)
                state.asrStatus.activeBackend == SpeechInputMode.CACTUS_WHISTLE_STT ->
                    stringResource(R.string.dictation_model_name_whistle)
                else -> stringResource(R.string.dictation_model_name_none)
            }
            Text(
                text = stringResource(R.string.dictation_model_selector_label, activeModelName),
                style = type.bodySmall,
                color = atlas.inkSoft,
                modifier = Modifier.weight(1f),
            )
            if (state.asrStatus.diarizationAvailable) {
                Text(
                    text = stringResource(R.string.dictation_diarization_on_badge),
                    style = type.bodySmall,
                    color = atlas.ok,
                    modifier = Modifier.padding(end = space.space2),
                )
            }
            OutlinedButton(
                onClick = { onShowAsrSheet() },
                enabled = !state.isTranscribing,
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .testTag("${context.packageName}:id/dictation_model_selector"),
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, atlas.borderStrong),
                colors = StillwaterControls.outlinedColors(),
            ) {
                Text(
                    stringResource(R.string.dictation_model_change_button),
                    style = type.bodySmall,
                )
            }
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
                        onShowAsrSheet()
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
                    onClick = { onShowAsrSheet() },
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
                    text = "${TranscriptExporter.formatMmSs(positionMs)} / " +
                        TranscriptExporter.formatMmSs(durationMs),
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

        if (state.asrStatus.hasReadyBackend && !state.asrStatus.diarizationAvailable && !bundle.isAudioOnly) {
            Text(
                text = stringResource(R.string.dictation_diarization_missing_hint),
                style = type.bodySmall,
                color = atlas.inkMuted,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onShowAsrSheet() }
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
