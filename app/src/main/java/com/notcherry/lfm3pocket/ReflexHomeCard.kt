package com.notcherry.lfm3pocket

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/**
 * Batch 6 (audit panel 8): when a Reflex candidate exists it surfaces on
 * Home as one quiet decision card instead of waiting at the bottom of
 * the longest scroll in Settings. Evidence in human numbers, no raw
 * tool names, no gold — Home's one gold action stays Open chat (or the
 * model download). Tapping opens Settings at the Reflexes section,
 * where shadow/install/rollback live behind the same consent promise.
 */
@Composable
internal fun ReflexCandidateCard(
    support: Int,
    accuracyPercent: Int,
    packageName: String,
    onReview: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, atlas.border)
            .clickable(role = Role.Button, onClick = onReview)
            .heightIn(min = 48.dp)
            .padding(horizontal = space.space5, vertical = space.space4)
            .testTag("$packageName:id/home_reflex_candidate"),
    ) {
        Text(
            stringResource(R.string.settings_reflex_heading),
            style = type.label,
            color = atlas.inkMuted,
        )
        Spacer(Modifier.height(space.space2))
        Text(
            stringResource(R.string.home_reflex_candidate_title),
            style = type.title,
            color = atlas.ink,
        )
        Spacer(Modifier.height(space.space2))
        Text(
            stringResource(R.string.home_reflex_candidate_body, support, accuracyPercent),
            style = type.bodySmall,
            color = atlas.inkSoft,
        )
        Spacer(Modifier.height(space.space3))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.home_reflex_candidate_action),
                style = type.body,
                color = atlas.ink,
                modifier = Modifier.weight(1f),
            )
            Text("›", style = type.body, color = atlas.inkMuted)
        }
    }
}
