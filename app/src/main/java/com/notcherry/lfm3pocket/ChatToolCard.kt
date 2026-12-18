package com.notcherry.lfm3pocket

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/** Tool-approval card extracted from [ChatPanel] (batch 49 split); body verbatim. */
@Suppress("LongMethod")
@Composable
internal fun ChatToolCard(
    card: ChatPanel.ToolCardState,
    tag: (String) -> String,
    onDismiss: () -> Unit,
    openSettings: Runnable,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = space.space3, vertical = space.space2)
            .background(atlas.surfaceRaised, MaterialTheme.shapes.large)
            .border(1.dp, atlas.borderStrong, MaterialTheme.shapes.large)
            .padding(space.space4),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.android_action),
                style = type.title,
                color = atlas.ink,
            )
            if (!card.pending) {
                TextButton(
                    onClick = { onDismiss() },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag(tag("tool_dismiss")),
                    contentPadding = PaddingValues(horizontal = space.space2, vertical = 2.dp),
                    colors = StillwaterControls.textButtonColors(),
                ) {
                    Text(stringResource(R.string.dismiss), style = type.label, color = atlas.inkMuted)
                }
            }
        }
        Spacer(Modifier.height(space.space1))
        // Scroll ONLY the details/preview body so Approve/Decline buttons remain
        // permanently visible and unclipped even at fontScale = 2.0 (AGENTS.md §2.6).
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                card.details,
                style = type.mono,
                color = atlas.ink,
                modifier = Modifier.testTag(tag("tool_details")),
            )
            if (card.result.isNotBlank()) {
                Text(
                    card.result,
                    style = type.mono,
                    color = atlas.ink,
                    modifier = Modifier
                        .padding(top = space.space1)
                        .testTag(tag("tool_result")),
                )
            }
        }
        if (card.risk.isNotBlank()) {
            Text(
                card.risk,
                style = type.mono,
                color = riskColor(card.risk, atlas),
                modifier = Modifier
                    .padding(top = space.space2)
                    .testTag(tag("tool_risk")),
            )
        }
        Text(
            card.status,
            style = type.bodySmall,
            color = atlas.inkMuted,
            modifier = Modifier
                .padding(top = space.space1)
                .testTag(tag("tool_status")),
        )
        if (card.pending) {
            Row(
                Modifier.padding(top = space.space3),
                horizontalArrangement = Arrangement.spacedBy(space.space2),
            ) {
                OutlinedButton(
                    onClick = { card.reject?.run() },
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 42.dp)
                        .testTag(tag("tool_reject")),
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, atlas.danger),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = atlas.danger,
                        disabledContentColor = atlas.inkDisabled,
                    ),
                ) { Text(stringResource(R.string.reject)) }
                Button(
                    onClick = { card.approve?.run() },
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 42.dp)
                        .testTag(tag("tool_approve")),
                    shape = MaterialTheme.shapes.medium,
                    colors = StillwaterControls.buttonColors(),
                ) { Text(stringResource(R.string.approve)) }
            }
        } else if (card.showOpenSettings) {
            Row(
                Modifier.padding(top = space.space3),
                horizontalArrangement = Arrangement.spacedBy(space.space2),
            ) {
                Button(
                    onClick = { (card.openSettingsOverride ?: openSettings).run() },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 42.dp)
                        .testTag(tag("tool_open_settings")),
                    shape = MaterialTheme.shapes.medium,
                    colors = StillwaterControls.buttonColors(),
                ) { Text(stringResource(R.string.open_settings_action)) }
            }
        }
    }
}

internal fun riskColor(risk: String, atlas: com.notcherry.lfm3pocket.ui.theme.AtlasColors) =
    when {
        risk.contains("confirm", ignoreCase = true) || risk.contains("danger", ignoreCase = true) -> atlas.danger
        risk.contains("caution", ignoreCase = true) || risk.contains("elevated", ignoreCase = true) -> atlas.warn
        else -> atlas.ok
    }
