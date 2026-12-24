package com.notcherry.lfm3pocket.dictation

import android.os.Handler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.DictationLiveMode(
    state: DictationSessionController.UiState,
    controller: DictationSessionController,
    mainHandler: Handler,
    onShowAsrSheet: () -> Unit,
    onRequestStartRecording: () -> Unit,
    onOpenDetail: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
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
        LiveMeterPanel(controller.liveMeter)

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
                        onShowAsrSheet()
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
            LiveNotice.DIARIZER_UNAVAILABLE -> R.string.dictation_live_diarizer_unavailable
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
                    state.liveSnapshot.notice == LiveNotice.DIARIZER_UNAVAILABLE ||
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
                        .clickable { onShowAsrSheet() },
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
                onClick = { onRequestStartRecording() },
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
                            onOpenDetail()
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

@Composable
private fun LiveMeterPanel(meterFlow: StateFlow<DictationSessionController.LiveMeterState>) {
    val meter by meterFlow.collectAsState()
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Text(
        text = TranscriptExporter.formatMmSs(meter.elapsedMs),
        style = type.title,
        color = atlas.ink,
    )
    Spacer(Modifier.height(space.space1))
    Text(
        text = if (meter.speechActive) {
            stringResource(R.string.dictation_vad_speech)
        } else {
            stringResource(R.string.dictation_vad_idle)
        },
        style = type.bodySmall,
        color = if (meter.speechActive) atlas.ok else atlas.inkMuted,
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
        val bars = meter.bars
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
}
