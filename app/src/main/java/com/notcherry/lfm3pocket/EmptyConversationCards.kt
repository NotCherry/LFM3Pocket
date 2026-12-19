package com.notcherry.lfm3pocket

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/** Model loading / no-model state above the starter jobs on the empty chat. */
@Composable
fun EmptyModelStateCard(
    packageName: String,
    modelReady: Boolean,
    modelLoading: Boolean,
    selectedModelName: String,
    onOpenSettings: () -> Unit,
) {
    when {
        !modelReady && modelLoading -> EmptyLoadingModelCard(packageName, selectedModelName)
        !modelReady -> EmptyNoModelCard(packageName, onOpenSettings)
    }
}

@Composable
private fun EmptyLoadingModelCard(packageName: String, selectedModelName: String) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    // Typography and air, not a card: loading is a state, not an interaction.
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("$packageName:id/chat_empty_loading_model"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(space.space2),
        ) {
            CircularProgressIndicator(
                Modifier.size(18.dp),
                color = atlas.inkMuted,
                trackColor = atlas.border,
                strokeWidth = 2.dp,
            )
            Text(
                text = stringResource(R.string.chat_empty_loading_model_title),
                style = type.title,
                color = atlas.ink,
            )
        }
        if (selectedModelName.isNotBlank()) {
            Spacer(Modifier.height(space.space1))
            Text(
                text = selectedModelName,
                style = type.mono,
                color = atlas.inkMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(space.space1))
        Text(
            text = stringResource(R.string.chat_empty_loading_model_body),
            style = type.bodySmall,
            color = atlas.inkSoft,
        )
    }
    Spacer(Modifier.height(space.space5))
}

@Composable
private fun EmptyNoModelCard(packageName: String, onOpenSettings: () -> Unit) {
    RecommendedModelCard(
        packageName = packageName,
        onOpenSettings = onOpenSettings,
    )
    Spacer(Modifier.height(MaterialTheme.atlasSpacing.space5))
}
