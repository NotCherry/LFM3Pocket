package com.notcherry.lfm3pocket.dictation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.R
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun AsrModelCard(
    title: String,
    description: String,
    isReady: Boolean,
    isActive: Boolean,
    isDownloading: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onSelect: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    activeBadgeLabel: String? = null,
    selectLabel: String? = null,
    downloadEnabled: Boolean = true,
) {
    val atlas = MaterialTheme.atlasColors
    val typeRoles = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = space.space2),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(space.space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = typeRoles.body,
                color = atlas.ink,
                modifier = Modifier.weight(1f),
            )
            if (isActive || activeBadgeLabel != null) {
                Text(
                    text = activeBadgeLabel ?: stringResource(R.string.dictation_asr_active_badge),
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
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, atlas.danger),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(stringResource(R.string.dictation_asr_cancel_download), style = typeRoles.bodySmall)
                }
            } else if (!isReady) {
                OutlinedButton(
                    onClick = onDownload,
                    enabled = downloadEnabled,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, if (downloadEnabled) atlas.borderStrong else atlas.border),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(stringResource(R.string.dictation_asr_download), style = typeRoles.bodySmall)
                }
            }
            if (isReady && !isActive && onSelect != null) {
                OutlinedButton(
                    onClick = onSelect,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, atlas.borderStrong),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(
                        selectLabel ?: stringResource(R.string.dictation_asr_use_engine),
                        style = typeRoles.bodySmall,
                    )
                }
            }
            if (isReady && !isDownloading && onRemove != null) {
                OutlinedButton(
                    onClick = onRemove,
                    modifier = Modifier.heightIn(min = 48.dp),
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
