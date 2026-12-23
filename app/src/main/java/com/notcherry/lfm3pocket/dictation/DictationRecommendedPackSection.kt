package com.notcherry.lfm3pocket.dictation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.SpeechInputMode
import com.notcherry.lfm3pocket.TsttModelManifest
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography
import java.util.Locale

/**
 * Batch 5: the one recommended pack for the user's language, with download
 * progress in place. This is the sheet's single gold action; the catalog
 * below it stays quiet. Internal so Paparazzi can render it directly.
 */
@Suppress("LongMethod")
@Composable
internal fun RecommendedPackSection(
    asrStatus: DictationAsrStatus,
    languageTag: String,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onSelect: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val typeRoles = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val pack = DictationRecommendedPack.forLanguage(languageTag)
    val locale = Locale.forLanguageTag(languageTag)
    val languageName = locale.getDisplayLanguage(locale).ifBlank { languageTag }
    val isParakeet = pack == RecommendedDictationPack.PARAKEET_V3
    val isReady = if (isParakeet) asrStatus.parakeetV3Ready else asrStatus.tsttAccurateReady
    val isActive = if (isParakeet) {
        asrStatus.parakeetV3Active
    } else {
        asrStatus.activeBackend == SpeechInputMode.TSTT_STT && asrStatus.tsttAccurateReady
    }
    val isDownloading = if (isParakeet) {
        asrStatus.parakeetV3Downloading
    } else {
        asrStatus.tsttDownloading &&
            asrStatus.downloadingTsttVariant == TsttModelManifest.Variant.ACCURATE
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.dictation_recommended_heading, languageName),
            style = typeRoles.label,
            color = atlas.inkMuted,
        )
        Spacer(Modifier.height(space.space1))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    if (isParakeet) {
                        R.string.dictation_asr_parakeet_v3_title
                    } else {
                        R.string.dictation_asr_tstt_accurate_title
                    },
                ),
                style = typeRoles.title,
                color = atlas.ink,
                modifier = Modifier.weight(1f),
            )
            if (isActive) {
                Text(
                    text = stringResource(R.string.dictation_asr_selected_badge),
                    style = typeRoles.label,
                    color = atlas.ok,
                )
            }
        }
        Spacer(Modifier.height(space.space1))
        Text(
            text = stringResource(
                if (isParakeet) {
                    R.string.dictation_recommended_reason_parakeet
                } else {
                    R.string.dictation_recommended_reason_tstt
                },
                languageName,
            ),
            style = typeRoles.bodySmall,
            color = atlas.inkMuted,
        )
        Spacer(Modifier.height(space.space2))
        RecommendedPackAction(
            asrStatus = asrStatus,
            isReady = isReady,
            isActive = isActive,
            isDownloading = isDownloading,
            onDownload = onDownload,
            onCancel = onCancel,
            onSelect = onSelect,
        )
    }
}

@Composable
@Suppress("LongMethod", "LongParameterList")
private fun RecommendedPackAction(
    asrStatus: DictationAsrStatus,
    isReady: Boolean,
    isActive: Boolean,
    isDownloading: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onSelect: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val typeRoles = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Column(modifier = Modifier.fillMaxWidth()) {
        when {
            isDownloading -> {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = atlas.accent,
                    trackColor = atlas.border,
                )
                Spacer(Modifier.height(space.space1))
                Text(
                    text = asrStatus.downloadProgressText
                        ?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.dictation_downloading),
                    style = typeRoles.bodySmall,
                    color = atlas.inkSoft,
                )
                Spacer(Modifier.height(space.space1))
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, atlas.danger),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(
                        stringResource(R.string.dictation_asr_cancel_download),
                        style = typeRoles.bodySmall,
                    )
                }
            }
            !isReady -> {
                Button(
                    onClick = onDownload,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("dictation_download_recommended"),
                    shape = MaterialTheme.shapes.medium,
                    colors = StillwaterControls.buttonColors(),
                ) {
                    Text(
                        stringResource(R.string.dictation_get_recommended),
                        style = typeRoles.body,
                    )
                }
            }
            !isActive -> {
                OutlinedButton(
                    onClick = onSelect,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, atlas.borderStrong),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(
                        stringResource(R.string.dictation_asr_use_engine),
                        style = typeRoles.bodySmall,
                    )
                }
            }
        }
    }
}
