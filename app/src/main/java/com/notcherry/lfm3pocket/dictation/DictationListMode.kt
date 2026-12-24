package com.notcherry.lfm3pocket.dictation

import android.os.Handler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography
import java.util.Locale

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun ColumnScope.DictationListMode(
    state: DictationSessionController.UiState,
    controller: DictationSessionController,
    mainHandler: Handler,
    onModeChange: (DictationViewMode) -> Unit,
    onOpenDetail: () -> Unit,
    onShowModels: () -> Unit = {},
) {
    val context = LocalContext.current
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .padding(horizontal = space.screen, vertical = space.space5),
    ) {
        val audioImportLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri != null) {
                controller.importAudioFile(uri) {
                    mainHandler.post {
                        onOpenDetail()
                    }
                }
            }
        }

        // Mockup dictation panel: eyebrow, serif hero, one sentence.
        // Typography is the header; no app bar above it (#567).
        Text(
            text = stringResource(R.string.dictation_eyebrow),
            style = type.label,
            color = atlas.inkMuted,
        )
        Spacer(Modifier.height(space.space4))
        Text(
            text = stringResource(R.string.dictation_hero_title),
            style = type.headline,
            color = atlas.ink,
        )
        Spacer(Modifier.height(space.space2))
        Text(
            text = stringResource(R.string.dictation_hero_body),
            style = type.body,
            color = atlas.inkSoft,
        )
        Spacer(Modifier.height(space.space6))

        val needsPack = !state.asrStatus.hasAnyAsrBackend && !state.isRecording
        if (needsPack) {
            // Batch 5: one decision first. Recording still works without a
            // pack (audio is saved losslessly), so it stays available below
            // as the quiet action, with the reason stated in plain language.
            Text(
                text = stringResource(R.string.dictation_no_pack_title),
                style = type.title,
                color = atlas.ink,
            )
            Spacer(Modifier.height(space.space1))
            Text(
                text = stringResource(R.string.dictation_no_pack_body),
                style = type.bodySmall,
                color = atlas.inkMuted,
            )
            Spacer(Modifier.height(space.space2))
            if (state.asrStatus.parakeetV3Downloading || state.asrStatus.tsttDownloading) {
                Text(
                    text = state.asrStatus.downloadProgressText
                        ?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.dictation_downloading),
                    style = type.bodySmall,
                    color = atlas.inkSoft,
                )
                Spacer(Modifier.height(space.space2))
            }
            Button(
                onClick = onShowModels,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("${context.packageName}:id/dictation_get_recommended"),
                shape = MaterialTheme.shapes.medium,
                colors = StillwaterControls.buttonColors(),
            ) {
                Text(
                    text = stringResource(R.string.dictation_get_recommended),
                    style = type.body,
                )
            }
            Spacer(Modifier.height(space.space2))
        } else if (!state.isRecording) {
            DictationActiveSetupCard(asrStatus = state.asrStatus)
            Spacer(Modifier.height(space.space2))
        }

        val newRecordingLabel = if (state.isRecording) {
            stringResource(R.string.dictation_resume_active_recording)
        } else {
            stringResource(R.string.dictation_new_recording)
        }
        if (needsPack) {
            OutlinedButton(
                onClick = { onModeChange(DictationViewMode.LIVE) },
                enabled = !state.isImporting && !state.isSaving,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("${context.packageName}:id/dictation_new_record"),
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, atlas.borderStrong),
                colors = StillwaterControls.outlinedColors(),
            ) {
                Text(text = newRecordingLabel, style = type.body, color = atlas.ink)
            }
        } else {
            Button(
                onClick = { onModeChange(DictationViewMode.LIVE) },
                enabled = !state.isImporting && !state.isSaving,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("${context.packageName}:id/dictation_new_record"),
                shape = MaterialTheme.shapes.medium,
                colors = StillwaterControls.buttonColors(),
            ) {
                Text(text = newRecordingLabel, style = type.body)
            }
        }
        // Disabled actions carry their reason (design standards, honest states).
        val disabledReason = when {
            state.isSaving -> stringResource(R.string.dictation_disabled_saving)
            state.isImporting -> stringResource(R.string.dictation_disabled_importing)
            else -> null
        }
        if (disabledReason != null) {
            Spacer(Modifier.height(space.space1))
            Text(text = disabledReason, style = type.bodySmall, color = atlas.inkMuted)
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
        // The full catalog stays one quiet row away (mockup: "All
        // models" under the recommended pack), never a header button.
        TextButton(
            onClick = onShowModels,
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = space.space2),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("${context.packageName}:id/dictation_asr_button"),
            colors = StillwaterControls.textButtonColors(),
        ) {
            Text(
                text = stringResource(R.string.dictation_all_models) + "  ›",
                style = type.bodySmall,
                color = atlas.inkSoft,
            )
        }
        Spacer(Modifier.height(space.space2))

        if (state.sessions.isEmpty()) {
            Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                Spacer(Modifier.height(space.space3))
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
                            .clickable {
                                controller.refreshSessions(openSessionId = session.id) {
                                    mainHandler.post {
                                        onOpenDetail()
                                    }
                                }
                            }
                            .padding(vertical = space.space2),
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
                                color = atlas.inkMuted,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = when (session.languageHint) {
                                "audio" -> stringResource(R.string.dictation_status_audio_only)
                                "multi", "eu-25" -> stringResource(R.string.dictation_status_multilingual)
                                else -> {
                                    val status = when (session.status) {
                                        "TRANSCRIBED", "LIVE_TRANSCRIBED" ->
                                            stringResource(R.string.dictation_status_transcribed)
                                        "RECORDED" ->
                                            stringResource(R.string.dictation_status_recorded)
                                        else -> ""
                                    }
                                    listOf(
                                        session.languageHint.uppercase(Locale.US),
                                        status,
                                    ).filter { it.isNotBlank() }.joinToString(" \u2022 ")
                                }
                            },
                            style = type.bodySmall,
                            color = atlas.inkMuted,
                        )
                        Spacer(Modifier.height(space.space2))
                        HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
                    }
                }
            }
        }
    }
}
