package com.notcherry.lfm3pocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography
import java.util.Locale

/** Muted uppercase section kicker matching the Settings index (`NORMAL` / `ADVANCED`). */
@Composable
internal fun LedgerKicker(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(Locale.getDefault()),
        style = MaterialTheme.atlasTypography.label,
        color = MaterialTheme.atlasColors.inkMuted,
        modifier = modifier.fillMaxWidth(),
    )
}

/** Flat Settings-list row (`label` left, muted `value` + `›` right) with 48dp touch floor. */
@Composable
internal fun LedgerRow(
    label: String,
    value: String? = null,
    subtitle: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val rowModifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .let { base ->
            if (onClick != null) {
                base.clickable(enabled = enabled, onClick = onClick)
            } else {
                base
            }
        }
        .padding(vertical = 10.dp)
    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(space.space2),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = type.body,
                color = if (enabled) atlas.ink else atlas.inkDisabled,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = type.bodySmall,
                    color = atlas.inkMuted,
                )
            }
        }
        if (!value.isNullOrBlank()) {
            Text(
                text = value,
                style = type.bodySmall,
                color = atlas.inkMuted,
            )
        }
        if (onClick != null) {
            Text(
                text = "›",
                style = type.title,
                color = atlas.inkMuted,
            )
        }
    }
    HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
}

/** Boxless flat Settings-list entry for a saved GGUF model (2A Pill & Hairline). */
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

    val statusText = when {
        isLoaded && isDefault ->
            stringResource(R.string.model_badge_loaded) + " · " + stringResource(R.string.model_badge_default)
        isLoaded -> stringResource(R.string.model_badge_loaded)
        isDefault -> stringResource(R.string.model_badge_default)
        else -> ModelLibraryStore.formatSize(model.sizeBytes).ifEmpty { null }
    }
    val statusColor = when {
        isLoaded -> atlas.ok
        isDefault -> atlas.inkSoft
        else -> atlas.inkMuted
    }
    val sourceLabel = stringResource(
        if (model.source == ModelLibraryStore.Source.EXTERNAL_URI) {
            R.string.model_source_link
        } else {
            R.string.model_source_copy
        },
    )
    val sizeLabel = ModelLibraryStore.formatSize(model.sizeBytes)
    val projText = when {
        effectiveProjector == null -> stringResource(R.string.projector_none)
        autoMatched -> effectiveProjector.displayName + " (" +
            stringResource(R.string.model_badge_auto_matched) + ")"
        else -> effectiveProjector.displayName
    }
    val metaLine = buildString {
        append(modalityString(modality))
        append(" · ")
        append(sourceLabel)
        if ((isLoaded || isDefault) && sizeLabel.isNotEmpty()) {
            append(" · ")
            append(sizeLabel)
        }
        if (model.familyLabel.isNotEmpty()) {
            append(" · ")
            append(model.familyLabel)
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = space.space2),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(space.space2),
        ) {
            Text(
                text = model.displayName,
                style = type.body,
                color = atlas.ink,
                modifier = Modifier.weight(1f),
            )
            if (!statusText.isNullOrBlank()) {
                Text(
                    text = statusText,
                    style = type.bodySmall,
                    color = statusColor,
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(text = metaLine, style = type.bodySmall, color = atlas.inkMuted)
        Text(
            text = stringResource(R.string.projector_label, projText),
            style = type.bodySmall,
            color = atlas.inkMuted,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(space.space3),
            verticalArrangement = Arrangement.Center,
        ) {
            if (!isLoaded) {
                TextButton(
                    onClick = onLoad,
                    enabled = !busy,
                    modifier = Modifier.minimumInteractiveComponentSize().heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
                    colors = StillwaterControls.textButtonColors(),
                ) {
                    Text(stringResource(R.string.model_action_load))
                }
            }
            if (!isDefault) {
                TextButton(
                    onClick = onSetDefault,
                    enabled = !busy,
                    modifier = Modifier.minimumInteractiveComponentSize().heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
                    colors = StillwaterControls.textButtonColors(),
                ) {
                    Text(
                        stringResource(R.string.model_action_set_default),
                        color = if (!busy) atlas.inkSoft else atlas.inkDisabled,
                    )
                }
            }
            TextButton(
                onClick = onPickProjector,
                enabled = !busy,
                modifier = Modifier.minimumInteractiveComponentSize().heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
                colors = StillwaterControls.textButtonColors(),
            ) {
                Text(
                    stringResource(R.string.model_action_projector),
                    color = if (!busy) atlas.inkSoft else atlas.inkDisabled,
                )
            }
            TextButton(
                onClick = onRemove,
                enabled = !busy,
                modifier = Modifier.minimumInteractiveComponentSize().heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
                colors = StillwaterControls.dangerTextColors(),
            ) {
                Text(stringResource(R.string.model_action_remove))
            }
        }
    }
    HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
}

/** Boxless flat Settings-list entry for a saved mmproj projector (2A Pill & Hairline). */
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

    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = space.space2),
    ) {
        Text(text = projector.displayName, style = type.body, color = atlas.ink)
        Spacer(Modifier.height(2.dp))
        Text(text = meta, style = type.bodySmall, color = atlas.inkMuted)
        Text(
            text = if (pairedModelNames.isEmpty()) {
                stringResource(R.string.saved_projectors_unused)
            } else {
                stringResource(R.string.saved_projectors_used_by, pairedModelNames.joinToString(", "))
            },
            style = type.bodySmall,
            color = atlas.inkSoft,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(space.space3),
            verticalArrangement = Arrangement.Center,
        ) {
            if (canPair) {
                TextButton(
                    onClick = onPair,
                    enabled = !busy,
                    modifier = Modifier.minimumInteractiveComponentSize().heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
                    colors = StillwaterControls.textButtonColors(),
                ) {
                    Text(
                        stringResource(R.string.model_action_pair),
                        color = if (!busy) atlas.inkSoft else atlas.inkDisabled,
                    )
                }
            }
            TextButton(
                onClick = onRemove,
                enabled = !busy,
                modifier = Modifier.minimumInteractiveComponentSize().heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
                colors = StillwaterControls.dangerTextColors(),
            ) {
                Text(stringResource(R.string.model_action_remove))
            }
        }
    }
    HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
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
