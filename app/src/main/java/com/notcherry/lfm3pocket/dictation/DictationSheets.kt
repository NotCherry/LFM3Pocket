package com.notcherry.lfm3pocket.dictation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.MeetingSessionBundle
import com.notcherry.lfm3pocket.ModelDownloadKind
import com.notcherry.lfm3pocket.ModelDownloadManager
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.SessionSpeakerEntity
import com.notcherry.lfm3pocket.SpeechInputMode
import com.notcherry.lfm3pocket.TsttModelManifest
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

internal enum class DictationSheetType {
    SUMMARY,
    AGENT,
    EXPORT,
    SPEAKERS,
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun DictationActionSheet(
    type: DictationSheetType,
    bundle: MeetingSessionBundle,
    onDismiss: () -> Unit,
    onOpenInChat: (draftPrompt: String) -> Unit,
    onExportFile: (ExportFormat, ExportOptions, String) -> Unit,
    onSaveSpeakerNames: (Map<String, String>) -> Unit,
    onMergeSpeakers: (sourceId: String, targetId: String) -> Unit,
    onEnrollSpeaker: (SessionSpeakerEntity) -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val typeRoles = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val clipboard = LocalClipboardManager.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = atlas.surfaceRaised,
        contentColor = atlas.ink,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = space.space4, vertical = space.space2),
        ) {
            when (type) {
                DictationSheetType.SUMMARY -> {
                    Text(
                        text = stringResource(R.string.dictation_sheet_summary_title),
                        style = typeRoles.title,
                        color = atlas.ink,
                    )
                    Spacer(Modifier.height(space.space1))
                    Text(
                        text = if (bundle.isAudioOnly) {
                            stringResource(R.string.dictation_audio_only_notice)
                        } else {
                            stringResource(R.string.dictation_sheet_summary_hint)
                        },
                        style = typeRoles.bodySmall,
                        color = if (bundle.isAudioOnly) atlas.warn else atlas.inkMuted,
                    )
                    Spacer(Modifier.height(space.space3))

                    val summaryPrompt = stringResource(R.string.dictation_prompt_exec_summary)
                    val actionPrompt = stringResource(R.string.dictation_prompt_action_items)
                    val decisionsPrompt = stringResource(R.string.dictation_prompt_decisions)

                    Button(
                        onClick = { onOpenInChat(summaryPrompt) },
                        enabled = !bundle.isAudioOnly,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.medium,
                        border = StillwaterControls.primaryBorder(enabled = !bundle.isAudioOnly),
                        colors = StillwaterControls.buttonColors(),
                    ) {
                        Text(
                            stringResource(R.string.dictation_preset_exec_summary),
                            style = typeRoles.body,
                        )
                    }
                    Spacer(Modifier.height(space.space2))
                    OutlinedButton(
                        onClick = { onOpenInChat(actionPrompt) },
                        enabled = !bundle.isAudioOnly,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, atlas.borderStrong),
                        colors = StillwaterControls.outlinedColors(),
                    ) {
                        Text(stringResource(R.string.dictation_preset_action_items), style = typeRoles.body)
                    }
                    Spacer(Modifier.height(space.space2))
                    OutlinedButton(
                        onClick = { onOpenInChat(decisionsPrompt) },
                        enabled = !bundle.isAudioOnly,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, atlas.borderStrong),
                        colors = StillwaterControls.outlinedColors(),
                    ) {
                        Text(stringResource(R.string.dictation_preset_decisions), style = typeRoles.body)
                    }
                }

                DictationSheetType.AGENT -> {
                    Text(
                        text = stringResource(R.string.dictation_sheet_agent_title),
                        style = typeRoles.title,
                        color = atlas.ink,
                    )
                    Spacer(Modifier.height(space.space1))
                    Text(
                        text = if (bundle.isAudioOnly) {
                            stringResource(R.string.dictation_audio_only_notice)
                        } else {
                            stringResource(R.string.dictation_sheet_agent_hint)
                        },
                        style = typeRoles.bodySmall,
                        color = if (bundle.isAudioOnly) atlas.warn else atlas.inkMuted,
                    )
                    Spacer(Modifier.height(space.space3))

                    val fileName = "${DictationFileHandoff.sanitizeFileStem(bundle.session.title, bundle.session.id)}.md"
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(atlas.surface, MaterialTheme.shapes.medium)
                            .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                            .padding(space.space3),
                    ) {
                        Text(fileName, style = typeRoles.mono, color = atlas.accent)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(R.string.dictation_turns_count, bundle.turns.size),
                            style = typeRoles.bodySmall,
                            color = atlas.inkMuted,
                        )
                    }
                    Spacer(Modifier.height(space.space3))

                    val openPrompt = stringResource(R.string.dictation_prompt_agent_open)
                    val toolsPrompt = stringResource(R.string.dictation_prompt_agent_tools)

                    Button(
                        onClick = { onOpenInChat(openPrompt) },
                        enabled = !bundle.isAudioOnly,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.medium,
                        border = StillwaterControls.primaryBorder(enabled = !bundle.isAudioOnly),
                        colors = StillwaterControls.buttonColors(),
                    ) {
                        Text(
                            stringResource(R.string.dictation_action_open_in_chat),
                            style = typeRoles.body,
                        )
                    }
                    Spacer(Modifier.height(space.space2))
                    OutlinedButton(
                        onClick = { onOpenInChat(toolsPrompt) },
                        enabled = !bundle.isAudioOnly,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, atlas.borderStrong),
                        colors = StillwaterControls.outlinedColors(),
                    ) {
                        Text(stringResource(R.string.dictation_action_extract_tools), style = typeRoles.body)
                    }
                }

                DictationSheetType.EXPORT -> {
                    var selectedFormat by remember { mutableStateOf(ExportFormat.SRT) }
                    var includeSpeakers by remember { mutableStateOf(true) }
                    var includeOverlaps by remember { mutableStateOf(true) }

                    val options = ExportOptions(
                        includeSpeakerNames = includeSpeakers,
                        includeOverlapTags = includeOverlaps,
                        includeHeader = true,
                    )
                    val previewText = remember(bundle, selectedFormat, includeSpeakers, includeOverlaps) {
                        TranscriptExporter.export(
                            title = bundle.session.title,
                            turns = bundle.alignedTurns(),
                            speakerNames = bundle.speakerNameMap(),
                            format = selectedFormat,
                            options = options,
                        )
                    }

                    Text(
                        text = stringResource(R.string.dictation_sheet_export_title),
                        style = typeRoles.title,
                        color = atlas.ink,
                    )
                    Spacer(Modifier.height(space.space1))
                    Text(
                        text = stringResource(R.string.dictation_sheet_export_hint),
                        style = typeRoles.bodySmall,
                        color = atlas.inkMuted,
                    )
                    Spacer(Modifier.height(space.space3))

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(space.space2),
                        verticalArrangement = Arrangement.spacedBy(space.space2),
                    ) {
                        ExportFormat.entries.forEach { fmt ->
                            val active = fmt == selectedFormat
                            OutlinedButton(
                                onClick = { selectedFormat = fmt },
                                shape = MaterialTheme.shapes.small,
                                border = BorderStroke(1.dp, if (active) atlas.accent else atlas.border),
                                colors = if (active) {
                                    StillwaterControls.buttonColors()
                                } else {
                                    StillwaterControls.outlinedColors()
                                },
                            ) {
                                Text(
                                    text = fmt.label,
                                    style = typeRoles.bodySmall,
                                    color = if (active) atlas.candleInk else atlas.inkSoft,
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(space.space2))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(space.space3),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includeSpeakers, onCheckedChange = { includeSpeakers = it })
                            Text(
                                stringResource(R.string.dictation_export_speakers),
                                style = typeRoles.bodySmall,
                                color = atlas.inkSoft,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includeOverlaps, onCheckedChange = { includeOverlaps = it })
                            Text(
                                stringResource(R.string.dictation_export_overlaps),
                                style = typeRoles.bodySmall,
                                color = atlas.inkSoft,
                            )
                        }
                    }

                    Spacer(Modifier.height(space.space2))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .background(atlas.codeBg, MaterialTheme.shapes.medium)
                            .border(1.dp, atlas.border, MaterialTheme.shapes.medium)
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(space.space3),
                    ) {
                        Text(
                            text = previewText.ifBlank { stringResource(R.string.dictation_empty_turns) },
                            style = typeRoles.mono,
                            color = atlas.inkSoft,
                        )
                    }

                    Spacer(Modifier.height(space.space3))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(space.space2),
                    ) {
                        Button(
                            onClick = { onExportFile(selectedFormat, options, previewText) },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            shape = MaterialTheme.shapes.medium,
                            colors = StillwaterControls.buttonColors(),
                        ) {
                            Text(
                                stringResource(R.string.dictation_action_save_share),
                                style = typeRoles.body,
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(previewText))
                                onDismiss()
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, atlas.borderStrong),
                            colors = StillwaterControls.outlinedColors(),
                        ) {
                            Text(stringResource(R.string.dictation_action_copy), style = typeRoles.body)
                        }
                    }
                }

                DictationSheetType.SPEAKERS -> {
                    val editedNames = remember(bundle.speakers) {
                        mutableStateMapOf<String, String>().apply {
                            bundle.speakers.forEach { put(it.speakerId, it.displayName) }
                        }
                    }
                    var mergeSourceId by remember(bundle.speakers) {
                        mutableStateOf(bundle.speakers.lastOrNull()?.speakerId)
                    }
                    var mergeTargetId by remember(bundle.speakers) {
                        mutableStateOf(bundle.speakers.firstOrNull()?.speakerId)
                    }
                    var confirmMerge by remember { mutableStateOf(false) }

                    Text(
                        text = stringResource(R.string.dictation_sheet_speakers_title),
                        style = typeRoles.title,
                        color = atlas.ink,
                    )
                    Spacer(Modifier.height(space.space1))
                    Text(
                        text = stringResource(R.string.dictation_sheet_speakers_hint),
                        style = typeRoles.bodySmall,
                        color = atlas.inkMuted,
                    )
                    Spacer(Modifier.height(space.space3))

                    bundle.speakers.forEachIndexed { idx, speaker ->
                        val hasEmbedding = speaker.centroidBlob != null && speaker.centroidBlob.size >= 4
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(space.space2),
                        ) {
                            Box(
                                Modifier
                                    .size(10.dp)
                                    .background(speakerAccentColor(idx), CircleShape),
                            )
                            OutlinedTextField(
                                value = editedNames[speaker.speakerId] ?: speaker.displayName,
                                onValueChange = { editedNames[speaker.speakerId] = it },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { onEnrollSpeaker(speaker) },
                                enabled = hasEmbedding,
                                modifier = Modifier.minimumInteractiveComponentSize(),
                                colors = StillwaterControls.textButtonColors(),
                            ) {
                                Text(
                                    text = when {
                                        speaker.enrolledProfileId != null ->
                                            stringResource(R.string.dictation_speaker_enrolled)
                                        hasEmbedding ->
                                            stringResource(R.string.dictation_speaker_enroll)
                                        else ->
                                            stringResource(R.string.dictation_speaker_no_embedding)
                                    },
                                    style = typeRoles.bodySmall,
                                    color = when {
                                        speaker.enrolledProfileId != null -> atlas.ok
                                        hasEmbedding -> atlas.accent
                                        else -> atlas.inkDisabled
                                    },
                                )
                            }
                        }
                        Spacer(Modifier.height(space.space2))
                    }

                    if (bundle.speakers.size >= 2) {
                        Spacer(Modifier.height(space.space2))
                        Text(
                            text = stringResource(R.string.dictation_merge_section_title),
                            style = typeRoles.label,
                            color = atlas.inkSoft,
                        )
                        Spacer(Modifier.height(space.space1))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(space.space1),
                            verticalArrangement = Arrangement.spacedBy(space.space1),
                        ) {
                            bundle.speakers.forEach { sp ->
                                val isSrc = sp.speakerId == mergeSourceId
                                OutlinedButton(
                                    onClick = { mergeSourceId = sp.speakerId },
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, if (isSrc) atlas.accent else atlas.border),
                                    colors = StillwaterControls.outlinedColors(),
                                ) {
                                    Text(
                                        stringResource(R.string.dictation_merge_from_chip, sp.displayName),
                                        style = typeRoles.bodySmall,
                                        color = if (isSrc) atlas.accent else atlas.inkSoft,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(space.space1))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(space.space1),
                            verticalArrangement = Arrangement.spacedBy(space.space1),
                        ) {
                            bundle.speakers.forEach { sp ->
                                val isDst = sp.speakerId == mergeTargetId
                                OutlinedButton(
                                    onClick = { mergeTargetId = sp.speakerId },
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, if (isDst) atlas.ok else atlas.border),
                                    colors = StillwaterControls.outlinedColors(),
                                ) {
                                    Text(
                                        stringResource(R.string.dictation_merge_into_chip, sp.displayName),
                                        style = typeRoles.bodySmall,
                                        color = if (isDst) atlas.ok else atlas.inkSoft,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(space.space2))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(space.space2),
                    ) {
                        if (bundle.speakers.size >= 2) {
                            OutlinedButton(
                                onClick = { confirmMerge = true },
                                enabled = mergeSourceId != null &&
                                    mergeTargetId != null &&
                                    mergeSourceId != mergeTargetId,
                                modifier = Modifier.heightIn(min = 48.dp),
                                shape = MaterialTheme.shapes.medium,
                                border = BorderStroke(1.dp, atlas.borderStrong),
                                colors = StillwaterControls.outlinedColors(),
                            ) {
                                Text(stringResource(R.string.dictation_action_merge_selected), style = typeRoles.bodySmall)
                            }
                        }
                        Button(
                            onClick = { onSaveSpeakerNames(editedNames.toMap()) },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            shape = MaterialTheme.shapes.medium,
                            colors = StillwaterControls.buttonColors(),
                        ) {
                            Text(
                                stringResource(R.string.dictation_action_save),
                                style = typeRoles.body,
                            )
                        }
                    }

                    if (confirmMerge && mergeSourceId != null && mergeTargetId != null && mergeSourceId != mergeTargetId) {
                        val srcName = editedNames[mergeSourceId] ?: mergeSourceId.orEmpty()
                        val dstName = editedNames[mergeTargetId] ?: mergeTargetId.orEmpty()
                        AlertDialog(
                            onDismissRequest = { confirmMerge = false },
                            containerColor = atlas.surfaceOverlay,
                            titleContentColor = atlas.ink,
                            textContentColor = atlas.inkSoft,
                            title = { Text(stringResource(R.string.dictation_merge_confirm_title)) },
                            text = { Text(stringResource(R.string.dictation_merge_confirm_body, srcName, dstName)) },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        confirmMerge = false
                                        onMergeSpeakers(mergeSourceId!!, mergeTargetId!!)
                                    },
                                ) {
                                    Text(stringResource(R.string.dictation_action_merge_selected), color = atlas.accent)
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { confirmMerge = false }) {
                                    Text(stringResource(R.string.dictation_back), color = atlas.inkSoft)
                                }
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(space.space5))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DictationAsrSheet(
    asrStatus: DictationAsrStatus,
    onDismiss: () -> Unit,
    onSelectEngine: (DictationAsrChoice) -> Unit,
    onDownloadParakeetV3: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelParakeetV3: () -> Unit,
    onRemoveParakeetV3: () -> Unit,
    onDownloadDiarization: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelDiarization: () -> Unit,
    onRemoveDiarization: () -> Unit,
    onDownloadNemotronLiveAsr: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelNemotronLiveAsr: () -> Unit,
    onRemoveNemotronLiveAsr: () -> Unit,
    onDownloadNemotronLiveDiar: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelNemotronLiveDiar: () -> Unit,
    onRemoveNemotronLiveDiar: () -> Unit,
    onDownloadTstt: (TsttModelManifest.Variant, Boolean) -> ModelDownloadManager.StartResult,
    onDownloadWhistle: (Boolean) -> ModelDownloadManager.StartResult,
    onCancelDownload: (ModelDownloadKind) -> Unit,
    onNotice: (String) -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val typeRoles = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pendingMeteredAction by remember { mutableStateOf<(() -> ModelDownloadManager.StartResult)?>(null) }
    var showRemoveParakeetConfirm by remember { mutableStateOf(false) }
    var showRemoveDiarizationConfirm by remember { mutableStateOf(false) }
    var showRemoveLiveAsrConfirm by remember { mutableStateOf(false) }
    var showRemoveLiveDiarConfirm by remember { mutableStateOf(false) }

    val startedMsg = stringResource(R.string.dictation_asr_download_started)
    val spaceMsg = stringResource(R.string.dictation_asr_download_space_error)
    val failedMsg = stringResource(R.string.dictation_asr_download_failed)

    fun handleStart(
        result: ModelDownloadManager.StartResult,
        retryMetered: () -> ModelDownloadManager.StartResult,
    ) {
        when (result) {
            ModelDownloadManager.StartResult.STARTED -> onNotice(startedMsg)
            ModelDownloadManager.StartResult.ALREADY_RUNNING -> onNotice(startedMsg)
            ModelDownloadManager.StartResult.METERED_NEEDS_CONFIRMATION -> pendingMeteredAction = retryMetered
            ModelDownloadManager.StartResult.INSUFFICIENT_SPACE -> onNotice(spaceMsg)
            ModelDownloadManager.StartResult.SCHEDULE_FAILED -> onNotice(failedMsg)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = atlas.surfaceRaised,
        contentColor = atlas.ink,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = space.space4, vertical = space.space2),
        ) {
            Text(
                text = stringResource(R.string.dictation_sheet_asr_title),
                style = typeRoles.title,
                color = atlas.ink,
            )
            Spacer(Modifier.height(space.space1))
            Text(
                text = stringResource(R.string.dictation_sheet_asr_hint),
                style = typeRoles.bodySmall,
                color = atlas.inkMuted,
            )
            Spacer(Modifier.height(space.space2))

            val statusLabel = when {
                asrStatus.parakeetV3Active -> stringResource(R.string.dictation_asr_ready_parakeet_v3)
                asrStatus.activeBackend == SpeechInputMode.TSTT_STT -> stringResource(
                    R.string.dictation_asr_ready_tstt,
                    asrStatus.activeTsttVariant?.wireName ?: "custom",
                )
                asrStatus.activeBackend == SpeechInputMode.CACTUS_WHISTLE_STT ->
                    stringResource(R.string.dictation_asr_ready_whistle)
                else -> stringResource(R.string.dictation_asr_not_installed)
            }
            Text(
                text = statusLabel,
                style = typeRoles.bodySmall,
                color = if (asrStatus.hasReadyBackend) atlas.ok else atlas.warn,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (asrStatus.diarizationReady) {
                    stringResource(R.string.dictation_diarization_ready_badge)
                } else {
                    stringResource(R.string.dictation_diarization_not_installed)
                },
                style = typeRoles.bodySmall,
                color = if (asrStatus.diarizationReady) atlas.ok else atlas.inkMuted,
            )
            if (!asrStatus.downloadProgressText.isNullOrBlank()) {
                Spacer(Modifier.height(space.space1))
                Text(
                    text = asrStatus.downloadProgressText,
                    style = typeRoles.mono,
                    color = atlas.accent,
                )
            }
            Spacer(Modifier.height(space.space3))

            AsrModelCard(
                title = stringResource(R.string.dictation_live_asr_title),
                description = stringResource(R.string.dictation_live_asr_desc),
                isReady = asrStatus.nemotronLiveAsrReady,
                isActive = asrStatus.nemotronLiveAsrReady,
                isDownloading = asrStatus.nemotronLiveAsrDownloading,
                onDownload = {
                    handleStart(
                        onDownloadNemotronLiveAsr(false),
                    ) { onDownloadNemotronLiveAsr(true) }
                },
                onCancel = onCancelNemotronLiveAsr,
                onSelect = {},
                onRemove = if (asrStatus.nemotronLiveAsrReady) ({ showRemoveLiveAsrConfirm = true }) else null,
            )
            Spacer(Modifier.height(space.space2))
            AsrModelCard(
                title = stringResource(R.string.dictation_live_diar_title),
                description = stringResource(R.string.dictation_live_diar_desc),
                isReady = asrStatus.nemotronLiveDiarReady,
                isActive = asrStatus.nemotronLiveDiarReady,
                isDownloading = asrStatus.nemotronLiveDiarDownloading,
                onDownload = {
                    handleStart(
                        onDownloadNemotronLiveDiar(false),
                    ) { onDownloadNemotronLiveDiar(true) }
                },
                onCancel = onCancelNemotronLiveDiar,
                onSelect = {},
                onRemove = if (asrStatus.nemotronLiveDiarReady) ({ showRemoveLiveDiarConfirm = true }) else null,
            )
            Spacer(Modifier.height(space.space2))
            AsrModelCard(
                title = stringResource(R.string.dictation_diarization_title),
                description = stringResource(R.string.dictation_diarization_desc),
                isReady = asrStatus.diarizationReady,
                isActive = asrStatus.diarizationReady,
                isDownloading = asrStatus.diarizationDownloading,
                onDownload = {
                    handleStart(
                        onDownloadDiarization(false),
                    ) { onDownloadDiarization(true) }
                },
                onCancel = onCancelDiarization,
                onSelect = {},
                onRemove = if (asrStatus.diarizationReady) ({ showRemoveDiarizationConfirm = true }) else null,
            )
            Spacer(Modifier.height(space.space2))
            AsrModelCard(
                title = stringResource(R.string.dictation_asr_parakeet_v3_title),
                description = stringResource(R.string.dictation_asr_parakeet_v3_desc),
                isReady = asrStatus.parakeetV3Ready,
                isActive = asrStatus.parakeetV3Active,
                isDownloading = asrStatus.parakeetV3Downloading,
                onDownload = {
                    handleStart(
                        onDownloadParakeetV3(false),
                    ) { onDownloadParakeetV3(true) }
                },
                onCancel = onCancelParakeetV3,
                onSelect = { onSelectEngine(DictationAsrChoice.PARAKEET_V3) },
                onRemove = if (asrStatus.parakeetV3Ready) ({ showRemoveParakeetConfirm = true }) else null,
            )
            Spacer(Modifier.height(space.space2))
            AsrModelCard(
                title = stringResource(R.string.dictation_asr_tstt_tiny_title),
                description = stringResource(R.string.dictation_asr_tstt_tiny_desc),
                isReady = asrStatus.tsttTinyReady,
                isActive = asrStatus.activeBackend == SpeechInputMode.TSTT_STT && asrStatus.tsttTinyReady,
                isDownloading = asrStatus.tsttDownloading &&
                    asrStatus.downloadingTsttVariant == TsttModelManifest.Variant.TINY,
                onDownload = {
                    handleStart(
                        onDownloadTstt(TsttModelManifest.Variant.TINY, false),
                    ) { onDownloadTstt(TsttModelManifest.Variant.TINY, true) }
                },
                onCancel = { onCancelDownload(ModelDownloadKind.TSTT) },
                onSelect = { onSelectEngine(DictationAsrChoice.TSTT) },
            )
            Spacer(Modifier.height(space.space2))
            AsrModelCard(
                title = stringResource(R.string.dictation_asr_tstt_accurate_title),
                description = stringResource(R.string.dictation_asr_tstt_accurate_desc),
                isReady = asrStatus.tsttAccurateReady,
                isActive = asrStatus.activeBackend == SpeechInputMode.TSTT_STT && asrStatus.tsttAccurateReady,
                isDownloading = asrStatus.tsttDownloading &&
                    asrStatus.downloadingTsttVariant == TsttModelManifest.Variant.ACCURATE,
                onDownload = {
                    handleStart(
                        onDownloadTstt(TsttModelManifest.Variant.ACCURATE, false),
                    ) { onDownloadTstt(TsttModelManifest.Variant.ACCURATE, true) }
                },
                onCancel = { onCancelDownload(ModelDownloadKind.TSTT) },
                onSelect = { onSelectEngine(DictationAsrChoice.TSTT) },
            )
            Spacer(Modifier.height(space.space2))
            AsrModelCard(
                title = stringResource(R.string.dictation_asr_whistle_title),
                description = stringResource(R.string.dictation_asr_whistle_desc),
                isReady = asrStatus.whistleReady,
                isActive = asrStatus.activeBackend == SpeechInputMode.CACTUS_WHISTLE_STT,
                isDownloading = asrStatus.whistleDownloading,
                onDownload = {
                    handleStart(
                        onDownloadWhistle(false),
                    ) { onDownloadWhistle(true) }
                },
                onCancel = { onCancelDownload(ModelDownloadKind.CACTUS_WHISTLE) },
                onSelect = { onSelectEngine(DictationAsrChoice.WHISTLE) },
            )
            Spacer(Modifier.height(space.space3))
            Text(
                text = stringResource(R.string.dictation_asr_attribution),
                style = typeRoles.bodySmall,
                color = atlas.inkMuted,
            )
            Spacer(Modifier.height(space.space5))
        }
    }

    if (showRemoveParakeetConfirm) {
        AlertDialog(
            onDismissRequest = { showRemoveParakeetConfirm = false },
            containerColor = atlas.surfaceOverlay,
            titleContentColor = atlas.ink,
            textContentColor = atlas.inkSoft,
            title = { Text(stringResource(R.string.dictation_asr_remove_confirm_title)) },
            text = { Text(stringResource(R.string.dictation_asr_remove_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveParakeetConfirm = false
                        onRemoveParakeetV3()
                    },
                ) {
                    Text(stringResource(R.string.dictation_asr_remove), color = atlas.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveParakeetConfirm = false }) {
                    Text(stringResource(R.string.dictation_back), color = atlas.inkSoft)
                }
            },
        )
    }

    if (showRemoveDiarizationConfirm) {
        AlertDialog(
            onDismissRequest = { showRemoveDiarizationConfirm = false },
            containerColor = atlas.surfaceOverlay,
            titleContentColor = atlas.ink,
            textContentColor = atlas.inkSoft,
            title = { Text(stringResource(R.string.dictation_diarization_remove_confirm_title)) },
            text = { Text(stringResource(R.string.dictation_diarization_remove_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveDiarizationConfirm = false
                        onRemoveDiarization()
                    },
                ) {
                    Text(stringResource(R.string.dictation_asr_remove), color = atlas.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveDiarizationConfirm = false }) {
                    Text(stringResource(R.string.dictation_back), color = atlas.inkSoft)
                }
            },
        )
    }

    if (showRemoveLiveAsrConfirm) {
        AlertDialog(
            onDismissRequest = { showRemoveLiveAsrConfirm = false },
            containerColor = atlas.surfaceOverlay,
            titleContentColor = atlas.ink,
            textContentColor = atlas.inkSoft,
            title = { Text(stringResource(R.string.dictation_live_asr_remove_confirm_title)) },
            text = { Text(stringResource(R.string.dictation_live_asr_remove_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveLiveAsrConfirm = false
                        onRemoveNemotronLiveAsr()
                    },
                ) {
                    Text(stringResource(R.string.dictation_asr_remove), color = atlas.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveLiveAsrConfirm = false }) {
                    Text(stringResource(R.string.dictation_back), color = atlas.inkSoft)
                }
            },
        )
    }

    if (showRemoveLiveDiarConfirm) {
        AlertDialog(
            onDismissRequest = { showRemoveLiveDiarConfirm = false },
            containerColor = atlas.surfaceOverlay,
            titleContentColor = atlas.ink,
            textContentColor = atlas.inkSoft,
            title = { Text(stringResource(R.string.dictation_live_diar_remove_confirm_title)) },
            text = { Text(stringResource(R.string.dictation_live_diar_remove_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveLiveDiarConfirm = false
                        onRemoveNemotronLiveDiar()
                    },
                ) {
                    Text(stringResource(R.string.dictation_asr_remove), color = atlas.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveLiveDiarConfirm = false }) {
                    Text(stringResource(R.string.dictation_back), color = atlas.inkSoft)
                }
            },
        )
    }

    if (pendingMeteredAction != null) {
        AlertDialog(
            onDismissRequest = { pendingMeteredAction = null },
            containerColor = atlas.surfaceOverlay,
            titleContentColor = atlas.ink,
            textContentColor = atlas.inkSoft,
            title = { Text(stringResource(R.string.dictation_asr_metered_title)) },
            text = { Text(stringResource(R.string.dictation_asr_metered_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val action = pendingMeteredAction
                        pendingMeteredAction = null
                        if (action != null) {
                            handleStart(action(), action)
                        }
                    },
                ) {
                    Text(stringResource(R.string.dictation_asr_metered_confirm), color = atlas.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingMeteredAction = null }) {
                    Text(stringResource(R.string.dictation_back), color = atlas.inkSoft)
                }
            },
        )
    }
}

@Composable
private fun AsrModelCard(
    title: String,
    description: String,
    isReady: Boolean,
    isActive: Boolean,
    isDownloading: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onSelect: () -> Unit,
    onRemove: (() -> Unit)? = null,
) {
    val atlas = MaterialTheme.atlasColors
    val typeRoles = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(atlas.surface, MaterialTheme.shapes.medium)
            .border(1.dp, if (isActive) atlas.accent else atlas.border, MaterialTheme.shapes.medium)
            .padding(space.space3),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = typeRoles.body,
                color = atlas.ink,
                modifier = Modifier.weight(1f),
            )
            if (isActive) {
                Text(
                    text = stringResource(R.string.dictation_asr_active_badge),
                    style = typeRoles.label,
                    color = atlas.ok,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = description,
            style = typeRoles.bodySmall,
            color = atlas.inkMuted,
        )
        Spacer(Modifier.height(space.space2))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(space.space2),
        ) {
            if (isDownloading) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.heightIn(min = 44.dp),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, atlas.danger),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(stringResource(R.string.dictation_asr_cancel_download), style = typeRoles.bodySmall)
                }
            } else if (!isReady) {
                Button(
                    onClick = onDownload,
                    modifier = Modifier.heightIn(min = 44.dp),
                    shape = MaterialTheme.shapes.small,
                    colors = StillwaterControls.buttonColors(),
                ) {
                    Text(stringResource(R.string.dictation_asr_download), style = typeRoles.bodySmall)
                }
            }
            if (isReady && !isActive) {
                OutlinedButton(
                    onClick = onSelect,
                    modifier = Modifier.heightIn(min = 44.dp),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, atlas.borderStrong),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(stringResource(R.string.dictation_asr_use_engine), style = typeRoles.bodySmall)
                }
            }
            if (isReady && !isDownloading && onRemove != null) {
                OutlinedButton(
                    onClick = onRemove,
                    modifier = Modifier.heightIn(min = 44.dp),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, atlas.border),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(
                        stringResource(R.string.dictation_asr_remove),
                        style = typeRoles.bodySmall,
                        color = atlas.danger,
                    )
                }
            }
        }
    }
}

@Composable
internal fun speakerAccentColor(index: Int): androidx.compose.ui.graphics.Color {
    val atlas = MaterialTheme.atlasColors
    return when (index % 4) {
        0 -> atlas.speaker1
        1 -> atlas.speaker2
        2 -> atlas.speaker3
        else -> atlas.speaker4
    }
}
