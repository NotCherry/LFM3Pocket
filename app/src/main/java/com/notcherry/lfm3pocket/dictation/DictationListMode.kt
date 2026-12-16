package com.notcherry.lfm3pocket.dictation

import android.os.Handler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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

@Suppress("LongMethod")
@Composable
internal fun ColumnScope.DictationListMode(
    state: DictationSessionController.UiState,
    controller: DictationSessionController,
    mainHandler: Handler,
    onModeChange: (DictationViewMode) -> Unit,
    onOpenDetail: () -> Unit,
) {
    val context = LocalContext.current
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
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
                        onOpenDetail()
                    }
                }
            }
        }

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
                                        onOpenDetail()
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
