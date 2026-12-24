package com.notcherry.lfm3pocket.dictation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.SpeechInputMode
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/**
 * Honest role-based summary of the user's active voice setup (Live captions, After-recording
 * transcription, and Speaker separation) shared by Dictation Home and the Models sheet.
 * Uses quiet spacing + hairline dividers (no outer bordered card per design-standards Rule #2).
 */
@Composable
internal fun DictationActiveSetupCard(
    asrStatus: DictationAsrStatus,
    modifier: Modifier = Modifier,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing

    val liveReady = asrStatus.nemotronLiveAsrReady
    val liveText = stringResource(
        if (liveReady) R.string.dictation_setup_nemotron_ready else R.string.dictation_setup_not_installed,
    )
    val (offlineText, offlineColor) = offlineSetupStatus(asrStatus)
    val diarLiveActive = asrStatus.nemotronLiveDiarReady && asrStatus.nemotronLiveAsrReady
    val diarLiveText = stringResource(
        if (diarLiveActive) R.string.dictation_setup_beta_ready else R.string.dictation_setup_not_installed,
    )
    val diarSavedText = stringResource(
        if (asrStatus.diarizationReady) R.string.dictation_setup_installed else R.string.dictation_setup_not_installed,
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = space.space2),
    ) {
        Text(
            text = stringResource(R.string.dictation_active_setup_heading),
            style = type.label,
            color = atlas.inkMuted,
        )
        Spacer(Modifier.height(space.space2))
        SetupRow(
            label = stringResource(R.string.dictation_setup_live_label),
            value = liveText,
            valueColor = if (liveReady) atlas.ok else atlas.inkMuted,
        )
        Spacer(Modifier.height(space.space1))
        SetupRow(
            label = stringResource(R.string.dictation_setup_offline_label),
            value = offlineText,
            valueColor = offlineColor,
        )
        Spacer(Modifier.height(space.space2))
        HorizontalDivider(color = atlas.borderSubtle, thickness = space.space1 / 4)
        Spacer(Modifier.height(space.space2))
        SetupRow(
            label = stringResource(R.string.dictation_setup_speakers_live_label),
            value = diarLiveText,
            valueColor = if (diarLiveActive) atlas.warn else atlas.inkMuted,
        )
        Spacer(Modifier.height(space.space1))
        SetupRow(
            label = stringResource(R.string.dictation_setup_speakers_saved_label),
            value = diarSavedText,
            valueColor = if (asrStatus.diarizationReady) atlas.ok else atlas.inkMuted,
        )
    }
}

@Composable
private fun offlineSetupStatus(asrStatus: DictationAsrStatus): Pair<String, Color> {
    val atlas = MaterialTheme.atlasColors
    return when {
        asrStatus.parakeetV3Active ->
            stringResource(R.string.dictation_setup_parakeet_ready) to atlas.ok
        asrStatus.nemotronOfflineFallbackActive ->
            stringResource(R.string.dictation_setup_nemotron_fallback) to atlas.warn
        asrStatus.activeBackend == SpeechInputMode.TSTT_STT ->
            stringResource(R.string.dictation_setup_tstt_ready) to atlas.ok
        asrStatus.activeBackend == SpeechInputMode.CACTUS_WHISTLE_STT ->
            stringResource(R.string.dictation_setup_whistle_ready) to atlas.ok
        else ->
            stringResource(R.string.dictation_setup_not_installed) to atlas.inkMuted
    }
}

@Composable
private fun SetupRow(
    label: String,
    value: String,
    valueColor: Color,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val stackVertically = LocalConfiguration.current.fontScale >= 1.5f
    if (stackVertically) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(text = label, style = type.bodySmall, color = atlas.inkMuted)
            Text(text = value, style = type.bodySmall, color = valueColor)
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(space.space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = type.bodySmall,
                color = atlas.inkMuted,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = value,
                style = type.bodySmall,
                color = valueColor,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
