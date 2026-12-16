package com.notcherry.lfm3pocket

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

@Composable
internal fun ModeToggleChip(
    text: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    if (selected) {
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.minimumInteractiveComponentSize(),
            shape = MaterialTheme.shapes.medium,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            colors = StillwaterControls.buttonColors(),
        ) {
            Text(text)
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.minimumInteractiveComponentSize(),
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, if (enabled) atlas.borderStrong else atlas.border),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            colors = StillwaterControls.outlinedColors(),
        ) {
            Text(text)
        }
    }
}

@Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList")
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SavedModelCard(
    model: ModelLibraryStore.SavedModel,
    effectiveProjector: ModelLibraryStore.SavedProjector?,
    autoMatched: Boolean,
    modality: ModelLibraryStore.Modality,
    isLoaded: Boolean,
    isDefault: Boolean,
    busy: Boolean,
    onLoad: () -> Unit,
    onSetDefault: () -> Unit,
    onPickProjector: () -> Unit,
    onRemove: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing

    Column(
        Modifier
            .fillMaxWidth()
            .background(atlas.surface, MaterialTheme.shapes.medium)
            .border(
                1.dp,
                if (isLoaded) atlas.accent else atlas.borderSubtle,
                MaterialTheme.shapes.medium,
            )
            .padding(space.space3),
    ) {
        Text(
            text = model.displayName,
            style = type.body,
            color = atlas.ink,
        )
        if (isLoaded || isDefault) {
            Spacer(Modifier.height(2.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(space.space2),
                verticalArrangement = Arrangement.spacedBy(space.space1),
            ) {
                if (isLoaded) {
                    Text(
                        text = "● " + stringResource(R.string.model_badge_loaded),
                        style = type.label,
                        color = atlas.ok,
                    )
                }
                if (isDefault) {
                    Text(
                        text = stringResource(R.string.model_badge_default),
                        style = type.label,
                        color = atlas.accent,
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        val sourceLabel = stringResource(
            if (model.source == ModelLibraryStore.Source.EXTERNAL_URI) {
                R.string.model_source_link
            } else {
                R.string.model_source_copy
            },
        )
        val sizeLabel = ModelLibraryStore.formatSize(model.sizeBytes)
        val metaLine = buildString {
            append(modalityString(modality))
            append(" · ")
            append(sourceLabel)
            if (sizeLabel.isNotEmpty()) {
                append(" · ")
                append(sizeLabel)
            }
            if (model.familyLabel.isNotEmpty()) {
                append(" · ")
                append(model.familyLabel)
            }
        }
        Text(
            text = metaLine,
            style = type.bodySmall,
            color = atlas.inkMuted,
        )
        Spacer(Modifier.height(2.dp))
        val projText = when {
            effectiveProjector == null -> stringResource(R.string.projector_none)
            autoMatched -> effectiveProjector.displayName + " (" +
                stringResource(R.string.model_badge_auto_matched) + ")"
            else -> effectiveProjector.displayName
        }
        Text(
            text = stringResource(R.string.projector_label, projText),
            style = type.bodySmall,
            color = atlas.inkSoft,
        )
        Spacer(Modifier.height(space.space2))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(space.space2),
            verticalArrangement = Arrangement.spacedBy(space.space1),
        ) {
            if (!isLoaded) {
                OutlinedButton(
                    onClick = onLoad,
                    enabled = !busy,
                    modifier = Modifier.minimumInteractiveComponentSize(),
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, if (!busy) atlas.accent else atlas.border),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(stringResource(R.string.model_action_load))
                }
            }
            if (!isDefault) {
                OutlinedButton(
                    onClick = onSetDefault,
                    enabled = !busy,
                    modifier = Modifier.minimumInteractiveComponentSize(),
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, if (!busy) atlas.borderStrong else atlas.border),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(stringResource(R.string.model_action_set_default))
                }
            }
            OutlinedButton(
                onClick = onPickProjector,
                enabled = !busy,
                modifier = Modifier.minimumInteractiveComponentSize(),
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, if (!busy) atlas.borderStrong else atlas.border),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                colors = StillwaterControls.outlinedColors(),
            ) {
                Text(stringResource(R.string.model_action_projector))
            }
            TextButton(
                onClick = onRemove,
                enabled = !busy,
                modifier = Modifier.minimumInteractiveComponentSize(),
                shape = MaterialTheme.shapes.medium,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                colors = StillwaterControls.dangerTextColors(),
            ) {
                Text(stringResource(R.string.model_action_remove))
            }
        }
    }
}

@Suppress("LongMethod", "LongParameterList")
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SavedProjectorCard(
    projector: ModelLibraryStore.SavedProjector,
    pairedModelNames: List<String>,
    canPair: Boolean,
    busy: Boolean,
    onPair: () -> Unit,
    onRemove: () -> Unit,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing

    Column(
        Modifier
            .fillMaxWidth()
            .background(atlas.surface, MaterialTheme.shapes.medium)
            .border(1.dp, atlas.borderSubtle, MaterialTheme.shapes.medium)
            .padding(space.space3),
    ) {
        Text(
            text = projector.displayName,
            style = type.body,
            color = atlas.ink,
        )
        Spacer(Modifier.height(2.dp))
        val sourceLabel = stringResource(
            if (projector.source == ModelLibraryStore.Source.EXTERNAL_URI) {
                R.string.model_source_link
            } else {
                R.string.model_source_copy
            },
        )
        val sizeLabel = ModelLibraryStore.formatSize(projector.sizeBytes)
        val meta = buildString {
            append(modalityString(projector.modality))
            append(" · ")
            append(sourceLabel)
            if (sizeLabel.isNotEmpty()) {
                append(" · ")
                append(sizeLabel)
            }
            if (projector.familyLabel.isNotEmpty()) {
                append(" · ")
                append(projector.familyLabel)
            }
        }
        Text(
            text = meta,
            style = type.bodySmall,
            color = atlas.inkMuted,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = if (pairedModelNames.isEmpty()) {
                stringResource(R.string.saved_projectors_unused)
            } else {
                stringResource(R.string.saved_projectors_used_by, pairedModelNames.joinToString(", "))
            },
            style = type.bodySmall,
            color = atlas.inkSoft,
        )
        Spacer(Modifier.height(space.space2))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(space.space2),
            verticalArrangement = Arrangement.spacedBy(space.space1),
        ) {
            if (canPair) {
                OutlinedButton(
                    onClick = onPair,
                    enabled = !busy,
                    modifier = Modifier.minimumInteractiveComponentSize(),
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, if (!busy) atlas.borderStrong else atlas.border),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    colors = StillwaterControls.outlinedColors(),
                ) {
                    Text(stringResource(R.string.model_action_pair))
                }
            }
            TextButton(
                onClick = onRemove,
                enabled = !busy,
                modifier = Modifier.minimumInteractiveComponentSize(),
                shape = MaterialTheme.shapes.medium,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                colors = StillwaterControls.dangerTextColors(),
            ) {
                Text(stringResource(R.string.model_action_remove))
            }
        }
    }
}

@Composable
internal fun modalityString(modality: ModelLibraryStore.Modality): String {
    return when (modality) {
        ModelLibraryStore.Modality.OMNI -> stringResource(R.string.model_modality_omni)
        ModelLibraryStore.Modality.VISION -> stringResource(R.string.model_modality_vision)
        ModelLibraryStore.Modality.AUDIO -> stringResource(R.string.model_modality_audio)
        ModelLibraryStore.Modality.TEXT -> stringResource(R.string.model_modality_text)
    }
}
