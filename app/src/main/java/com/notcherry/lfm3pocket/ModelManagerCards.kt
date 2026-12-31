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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
        modifier = modifier
            .fillMaxWidth()
            .semantics { heading() },
    )
}

/** Shared quiet 48dp+ text action used across Model hub rows. */
@Composable
internal fun LedgerTextButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    color: Color? = null,
    danger: Boolean = false,
) {
    val atlas = MaterialTheme.atlasColors
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = MaterialTheme.atlasSpacing.space12),
        contentPadding = PaddingValues(horizontal = 0.dp, vertical = MaterialTheme.atlasSpacing.space1),
        colors = if (danger) StillwaterControls.dangerTextColors() else StillwaterControls.textButtonColors(),
    ) {
        val textColor = when {
            danger -> if (enabled) atlas.danger else atlas.inkDisabled
            color != null -> if (enabled) color else atlas.inkDisabled
            else -> if (enabled) atlas.accent else atlas.inkDisabled
        }
        Text(text, color = textColor)
    }
}

/** Flat Settings-list row (`label` left, wrapped `value` + decorative `›` right). */
@OptIn(ExperimentalLayoutApi::class)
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
        .heightIn(min = space.space12)
        .let { base -> if (onClick != null) base.clickable(enabled = enabled, onClick = onClick) else base }
        .padding(vertical = space.space2)
    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(space.space2),
    ) {
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.Center,
        ) {
            Column(modifier = Modifier.padding(end = space.space2)) {
                Text(
                    text = label,
                    style = type.body,
                    color = if (enabled) atlas.ink else atlas.inkDisabled,
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(space.space1))
                    Text(text = subtitle, style = type.bodySmall, color = atlas.inkMuted)
                }
            }
            if (!value.isNullOrBlank()) {
                Text(
                    text = value,
                    style = type.bodySmall,
                    color = atlas.inkMuted,
                    modifier = Modifier.padding(top = space.space1),
                )
            }
        }
        if (onClick != null) {
            Text(
                text = "›",
                style = type.title,
                color = atlas.inkMuted,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
    HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
}

/** Boxless flat Settings-list entry for a saved GGUF model (2A Pill & Hairline). */
@Suppress("LongParameterList")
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
    val statusText = savedModelStatusText(model, isLoaded, isDefault)
    val statusColor = when {
        isLoaded -> atlas.ok
        isDefault -> atlas.inkSoft
        else -> atlas.inkMuted
    }
    val metaLine = savedModelMeta(model, modality, isLoaded || isDefault)
    val projText = savedModelProjectorText(effectiveProjector, autoMatched)

    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = space.space2),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = model.displayName,
                style = type.body,
                color = atlas.ink,
                modifier = Modifier.padding(end = space.space2),
            )
            if (!statusText.isNullOrBlank()) {
                Text(text = statusText, style = type.bodySmall, color = statusColor)
            }
        }
        Spacer(Modifier.height(space.space1))
        Text(text = metaLine, style = type.bodySmall, color = atlas.inkMuted)
        Text(text = stringResource(R.string.projector_label, projText), style = type.bodySmall, color = atlas.inkMuted)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(space.space4),
            verticalArrangement = Arrangement.Center,
        ) {
            if (!isLoaded) {
                LedgerTextButton(stringResource(R.string.model_action_load), onLoad, !busy)
            }
            if (!isDefault) {
                LedgerTextButton(stringResource(R.string.model_action_set_default), onSetDefault, !busy, atlas.inkSoft)
            }
            LedgerTextButton(stringResource(R.string.model_action_projector), onPickProjector, !busy, atlas.inkSoft)
            LedgerTextButton(stringResource(R.string.model_action_remove), onRemove, !busy, danger = true)
        }
    }
    HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
}

@Composable
private fun savedModelStatusText(
    model: ModelLibraryStore.SavedModel,
    isLoaded: Boolean,
    isDefault: Boolean,
): String? = when {
    isLoaded && isDefault ->
        stringResource(R.string.model_badge_loaded) + " · " + stringResource(R.string.model_badge_default)
    isLoaded -> stringResource(R.string.model_badge_loaded)
    isDefault -> stringResource(R.string.model_badge_default)
    else -> ModelLibraryStore.formatSize(model.sizeBytes).ifEmpty { null }
}

@Composable
private fun savedModelMeta(
    model: ModelLibraryStore.SavedModel,
    modality: ModelLibraryStore.Modality,
    includeSize: Boolean,
): String {
    val sourceLabel = stringResource(
        if (model.source == ModelLibraryStore.Source.EXTERNAL_URI) R.string.model_source_link
        else R.string.model_source_copy,
    )
    val sizeLabel = ModelLibraryStore.formatSize(model.sizeBytes)
    return buildString {
        append(modalityString(modality))
        append(" · ")
        append(sourceLabel)
        if (includeSize && sizeLabel.isNotEmpty()) append(" · $sizeLabel")
        if (model.familyLabel.isNotEmpty()) append(" · ${model.familyLabel}")
    }
}

@Composable
private fun savedModelProjectorText(
    effectiveProjector: ModelLibraryStore.SavedProjector?,
    autoMatched: Boolean,
): String = when {
    effectiveProjector == null -> stringResource(R.string.projector_none)
    autoMatched -> effectiveProjector.displayName + " (" + stringResource(R.string.model_badge_auto_matched) + ")"
    else -> effectiveProjector.displayName
}

/** Boxless flat Settings-list entry for a saved mmproj projector (2A Pill & Hairline). */
@Suppress("LongParameterList")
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
        if (projector.source == ModelLibraryStore.Source.EXTERNAL_URI) R.string.model_source_link
        else R.string.model_source_copy,
    )
    val sizeLabel = ModelLibraryStore.formatSize(projector.sizeBytes)
    val meta = buildString {
        append(modalityString(projector.modality))
        append(" · ")
        append(sourceLabel)
        if (sizeLabel.isNotEmpty()) append(" · $sizeLabel")
        if (projector.familyLabel.isNotEmpty()) append(" · ${projector.familyLabel}")
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = space.space2),
    ) {
        Text(text = projector.displayName, style = type.body, color = atlas.ink)
        Spacer(Modifier.height(space.space1))
        Text(text = meta, style = type.bodySmall, color = atlas.inkMuted)
        Text(
            text = if (pairedModelNames.isEmpty()) stringResource(R.string.saved_projectors_unused)
            else stringResource(R.string.saved_projectors_used_by, pairedModelNames.joinToString(", ")),
            style = type.bodySmall,
            color = atlas.inkSoft,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(space.space4),
            verticalArrangement = Arrangement.Center,
        ) {
            if (canPair) {
                LedgerTextButton(stringResource(R.string.model_action_pair), onPair, !busy, atlas.inkSoft)
            }
            LedgerTextButton(stringResource(R.string.model_action_remove), onRemove, !busy, danger = true)
        }
    }
    HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
}

@Composable
internal fun modalityString(modality: ModelLibraryStore.Modality): String = when (modality) {
    ModelLibraryStore.Modality.OMNI -> stringResource(R.string.model_modality_omni)
    ModelLibraryStore.Modality.VISION -> stringResource(R.string.model_modality_vision)
    ModelLibraryStore.Modality.AUDIO -> stringResource(R.string.model_modality_audio)
    ModelLibraryStore.Modality.TEXT -> stringResource(R.string.model_modality_text)
}
