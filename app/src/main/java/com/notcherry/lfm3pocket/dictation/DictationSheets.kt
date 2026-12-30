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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.MeetingSessionBundle
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.SessionSpeakerEntity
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
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        containerColor = atlas.surfaceOverlay,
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
                            pluralStringResource(R.plurals.dictation_turns_count, bundle.turns.size, bundle.turns.size),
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
                    val allTurns = remember(bundle) { bundle.alignedTurns() }
                    val speakerNames = remember(bundle) { bundle.speakerNameMap() }
                    val previewText = remember(
                        allTurns,
                        speakerNames,
                        selectedFormat,
                        includeSpeakers,
                        includeOverlaps,
                    ) {
                        val exported = TranscriptExporter.export(
                            title = bundle.session.title,
                            turns = allTurns.take(25),
                            speakerNames = speakerNames,
                            format = selectedFormat,
                            options = options,
                        )
                        if (allTurns.size > 25) "$exported\n…" else exported
                    }
                    fun buildFullExport(): String = TranscriptExporter.export(
                        title = bundle.session.title,
                        turns = allTurns,
                        speakerNames = speakerNames,
                        format = selectedFormat,
                        options = options,
                    )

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
                                shape = MaterialTheme.shapes.medium,
                                border = BorderStroke(1.dp, if (active) atlas.accent else atlas.borderStrong),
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
                            onClick = { onExportFile(selectedFormat, options, buildFullExport()) },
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
                                clipboard.setText(AnnotatedString(buildFullExport()))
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
                                shape = MaterialTheme.shapes.medium,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = atlas.ink,
                                    unfocusedTextColor = atlas.ink,
                                    focusedBorderColor = atlas.borderStrong,
                                    unfocusedBorderColor = atlas.borderStrong,
                                    cursorColor = atlas.accent,
                                    focusedContainerColor = atlas.surface,
                                    unfocusedContainerColor = atlas.surface,
                                ),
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
                                    shape = MaterialTheme.shapes.medium,
                                    border = BorderStroke(1.dp, if (isSrc) atlas.accent else atlas.borderStrong),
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
                                    shape = MaterialTheme.shapes.medium,
                                    border = BorderStroke(1.dp, if (isDst) atlas.ok else atlas.borderStrong),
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
                            modifier = Modifier.border(1.dp, atlas.borderStrong, MaterialTheme.shapes.large),
                            shape = MaterialTheme.shapes.large,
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
                                    shape = MaterialTheme.shapes.medium,
                                ) {
                                    Text(stringResource(R.string.dictation_action_merge_selected), color = atlas.accent)
                                }
                            },
                            dismissButton = {
                                TextButton(
                                    onClick = { confirmMerge = false },
                                    shape = MaterialTheme.shapes.medium,
                                ) {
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
