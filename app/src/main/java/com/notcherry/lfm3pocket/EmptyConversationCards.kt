package com.notcherry.lfm3pocket

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/** Model loading / no-model cards above the starter jobs on the empty chat state. */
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
    Column(
        Modifier
            .fillMaxWidth()
            .background(atlas.surfaceRaised, MaterialTheme.shapes.large)
            .border(1.dp, atlas.accent, MaterialTheme.shapes.large)
            .padding(space.space4)
            .testTag("$packageName:id/chat_empty_loading_model"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(space.space2),
        ) {
            CircularProgressIndicator(
                Modifier.size(18.dp),
                color = atlas.accent,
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
                color = atlas.accent,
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
        EmptyLoadingModelButton(packageName)
    }
    Spacer(Modifier.height(space.space5))
}

@Composable
private fun EmptyLoadingModelButton(packageName: String) {
    val atlas = MaterialTheme.atlasColors
    val space = MaterialTheme.atlasSpacing
    Spacer(Modifier.height(space.space3))
    OutlinedButton(
        onClick = {},
        enabled = false,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 42.dp)
            .testTag("$packageName:id/chat_empty_loading_button"),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, atlas.accent.copy(alpha = 0.6f)),
        colors = StillwaterControls.outlinedColors(),
    ) {
        CircularProgressIndicator(
            Modifier.size(14.dp),
            color = atlas.accent,
            trackColor = atlas.border,
            strokeWidth = 1.8.dp,
        )
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.loading_model))
    }}

@Composable
private fun EmptyNoModelCard(packageName: String, onOpenSettings: () -> Unit) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing

    Column(
        Modifier
            .fillMaxWidth()
            .background(atlas.surfaceRaised, MaterialTheme.shapes.large)
            .border(1.dp, atlas.borderStrong, MaterialTheme.shapes.large)
            .padding(space.space4),
    ) {
        Text(
            text = stringResource(R.string.chat_empty_no_model_title),
            style = type.title,
            color = atlas.ink,
        )
        Spacer(Modifier.height(space.space1))
        Text(
            text = stringResource(R.string.chat_empty_no_model_body),
            style = type.bodySmall,
            color = atlas.inkSoft,
        )
        Spacer(Modifier.height(space.space3))
        Button(
            onClick = onOpenSettings,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .heightIn(min = 42.dp)
                .testTag("$packageName:id/chat_empty_open_settings"),
            shape = MaterialTheme.shapes.medium,
            colors = StillwaterControls.buttonColors(),
        ) {
            Text(stringResource(R.string.chat_empty_open_settings))
        }
    }
    Spacer(Modifier.height(space.space5))
}
