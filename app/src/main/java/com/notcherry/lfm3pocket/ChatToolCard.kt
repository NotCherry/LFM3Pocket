package com.notcherry.lfm3pocket

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/** Tall-screen cap for the scrollable details/result body. */
private val DetailsCapMax = 220.dp

/** Floor so the question and the first result lines stay readable on short screens. */
private val DetailsCapMin = 96.dp

/**
 * Height reserved outside the details scroll: card padding, the Dismiss row
 * or the Approve/Reject row, and the pinned risk/status lines. Measured on a
 * 320x640 screen, where the chat panel offers about 340dp: the resolved timer
 * card was 394dp tall, so its status line fell below the panel and vanished
 * from the accessibility tree. Capping only the details body keeps the whole
 * pinned footer composed and visible; scrolling the whole card (the previous
 * fix) pushed that same footer below the fold instead.
 */
private val PinnedFooterReserve = 200.dp

/** Details/result scroll cap for the height the chat panel actually offers. */
internal fun toolCardDetailsCap(availableHeight: Dp): Dp {
    if (!availableHeight.value.isFinite()) return DetailsCapMax
    return (availableHeight - PinnedFooterReserve).coerceIn(DetailsCapMin, DetailsCapMax)
}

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
    // Only the details/result body scrolls. Dismiss, risk, status and
    // Approve/Reject are pinned outside any scroll so the decision and its
    // outcome are always on screen, even at fontScale = 2.0 (AGENTS.md §2.6).
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val detailsCap = toolCardDetailsCap(maxHeight)
        Column(
            Modifier
                .fillMaxWidth()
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
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = detailsCap)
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
}
