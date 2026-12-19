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
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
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
    // Design standards: 28dp margin on the 8pt grid, serif question, sans facts,
    // no duplicated "Android action" heading — the question is the heading.
    Column(
        Modifier
            .fillMaxWidth()
            // Small screens (320x640 CI emulator): cap + scroll the whole
            // card so status and Approve stay reachable instead of being
            // clipped below the composer.
            .heightIn(max = 400.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = space.space4)
            .background(atlas.surfaceRaised, MaterialTheme.shapes.large)
            .border(1.dp, atlas.borderStrong, MaterialTheme.shapes.large)
            .padding(horizontal = space.space6, vertical = space.space5),
    ) {
        if (!card.pending) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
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
        // Scroll ONLY the details/preview body so Approve/Decline buttons remain
        // permanently visible and unclipped even at fontScale = 2.0 (AGENTS.md §2.6).
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            // First line is the human question (serif); the facts below it are sans.
            // One Text so TalkBack and E2E read the whole consent copy as one node.
            val question = card.details.substringBefore('\n')
            val facts = card.details.substringAfter('\n', "")
            Text(
                buildAnnotatedString {
                    withStyle(type.title.toSpanStyle()) { append(question) }
                    if (facts.isNotBlank()) {
                        append("\n")
                        withStyle(type.body.toSpanStyle()) { append(facts) }
                    }
                },
                color = atlas.ink,
                modifier = Modifier.testTag(tag("tool_details")),
            )
            if (card.result.isNotBlank()) {
                Text(
                    card.result,
                    style = type.body,
                    color = atlas.ink,
                    modifier = Modifier
                        .padding(top = space.space2)
                        .testTag(tag("tool_result")),
                )
            }
        }
        if (card.risk.isNotBlank()) {
            Text(
                card.risk,
                style = type.bodySmall,
                color = if (card.riskConfirm) atlas.danger else atlas.inkMuted,
                modifier = Modifier
                    .padding(top = space.space3)
                    .testTag(tag("tool_risk")),
            )
        }
        Text(
            card.status,
            style = type.bodySmall,
            color = atlas.inkMuted,
            modifier = Modifier
                .padding(top = space.space2)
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
                        .heightIn(min = 48.dp)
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
                        .heightIn(min = 48.dp)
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
                        .heightIn(min = 48.dp)
                        .testTag(tag("tool_open_settings")),
                    shape = MaterialTheme.shapes.medium,
                    colors = StillwaterControls.buttonColors(),
                ) { Text(stringResource(R.string.open_settings_action)) }
            }
        }
    }
}

