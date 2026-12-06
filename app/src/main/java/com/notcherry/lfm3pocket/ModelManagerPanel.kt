package com.notcherry.lfm3pocket

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.notcherry.lfm3pocket.ui.theme.PocketTheme
import com.notcherry.lfm3pocket.ui.theme.StillwaterControls
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/** Unified Models & Projectors Hub hosted in Settings alongside tested SAF file pickers. */
class ModelManagerPanel @JvmOverloads constructor(
    context: Context,
    private val reload: Runnable,
    private val unload: Runnable,
    private val settings: Runnable,
    private val showSettingsAction: Boolean = true,
) : AbstractComposeView(context) {

    interface LibraryCallbacks {
        fun onLoadSavedModel(modelId: String)
        fun onSetDefaultModel(modelId: String)
        fun onSetStartupDefaultMode(mode: ModelLibraryStore.StartupDefaultMode)
        fun onOpenProjectorPicker(modelId: String)
        fun onDetachProjector(modelId: String)
        fun onRemoveSavedModel(modelId: String)
        fun onAssignProjector(projectorId: String)
        fun onRemoveSavedProjector(projectorId: String)
    }

    private data class Selection(
        val model: String = "",
        val projector: String = "",
        val busy: Boolean = false,
        val loaded: Boolean = false,
        val failed: Boolean = false,
        val loading: Boolean = false,
        val unloading: Boolean = false,
    )

    private data class LibraryState(
        val snapshot: ModelLibraryStore.Snapshot = ModelLibraryStore.Snapshot(
            emptyList(),
            emptyList(),
            "",
            ModelLibraryStore.StartupDefaultMode.PINNED,
        ),
        val activeModelKey: String = "",
    )

    private var settingsSummary by mutableStateOf("Loading inference settings...")
    private var selection by mutableStateOf(Selection())
    private var libraryState by mutableStateOf(LibraryState())
    private var callbacks: LibraryCallbacks? = null

    fun showSettings(summary: String) {
        settingsSummary = summary
    }

    fun setLibraryCallbacks(next: LibraryCallbacks?) {
        callbacks = next
    }

    @JvmOverloads
    fun updateSelection(
        model: String,
        projector: String,
        busy: Boolean,
        loaded: Boolean,
        failed: Boolean,
        loading: Boolean = false,
        unloading: Boolean = false,
    ) {
        selection = Selection(model, projector, busy, loaded, failed, loading, unloading)
    }

    fun updateLibrary(snapshot: ModelLibraryStore.Snapshot, activeModelKey: String) {
        libraryState = LibraryState(snapshot, activeModelKey)
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Content() {
        PocketTheme {
            val state = selection
            val lib = libraryState
            val snap = lib.snapshot
            val atlas = MaterialTheme.atlasColors
            val type = MaterialTheme.atlasTypography
            val space = MaterialTheme.atlasSpacing
            val modelName = state.model.ifEmpty { stringResource(R.string.model_none_selected) }
            val projectorName = state.projector.ifEmpty { stringResource(R.string.projector_none) }
            val canReload = !state.busy && !state.loading && !state.unloading && state.model.isNotEmpty()
            val canUnload = !state.busy && !state.loading && !state.unloading && state.loaded
            val activeSavedModel = remember(snap, lib.activeModelKey, state.model) {
                when {
                    lib.activeModelKey.isNotEmpty() -> snap.findModelByPathOrUri(lib.activeModelKey)
                    else -> snap.defaultModel()
                }
            }
            val activeIsDefault = activeSavedModel != null && activeSavedModel.id == snap.defaultModelId
            var projectorsExpanded by remember { mutableStateOf(true) }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(space.space3),
            ) {
                // 1. Active Model & Runtime Status Card
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(atlas.surface, MaterialTheme.shapes.medium)
                        .border(
                            1.dp,
                            when {
                                state.loading -> atlas.accent
                                state.loaded -> atlas.borderStrong
                                else -> atlas.border
                            },
                            MaterialTheme.shapes.medium,
                        )
                        .padding(space.space4),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(space.space2),
                    ) {
                        val dotColor = when {
                            state.loading -> atlas.accent
                            state.loaded -> atlas.ok
                            state.failed -> atlas.danger
                            else -> atlas.inkMuted
                        }
                        Box(
                            Modifier
                                .size(8.dp)
                                .background(dotColor, CircleShape),
                        )
                        Text(
                            text = when {
                                state.loading -> stringResource(R.string.loading_short)
                                state.unloading -> stringResource(R.string.unloading_model)
                                state.loaded -> stringResource(R.string.model_status_loaded)
                                state.failed -> stringResource(R.string.model_status_failed)
                                else -> stringResource(R.string.model_status_unloaded)
                            },
                            style = type.label,
                            color = dotColor,
                        )
                        if (activeIsDefault) {
                            Text(
                                text = "· " + stringResource(R.string.model_badge_default),
                                style = type.label,
                                color = atlas.accent,
                            )
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    // Wrap long GGUF names instead of ellipsizing chrome labels.
                    Text(
                        stringResource(R.string.model_label, modelName),
                        color = atlas.ink,
                        style = type.body,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.projector_label, projectorName),
                        color = atlas.inkSoft,
                        style = type.bodySmall,
                    )

                    if (activeSavedModel != null && callbacks != null) {
                        Spacer(Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(space.space2),
                            verticalArrangement = Arrangement.spacedBy(space.space1),
                        ) {
                            TextButton(
                                onClick = { callbacks?.onOpenProjectorPicker(activeSavedModel.id) },
                                enabled = !state.busy,
                                modifier = Modifier.minimumInteractiveComponentSize(),
                                shape = MaterialTheme.shapes.medium,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                colors = StillwaterControls.textButtonColors(),
                            ) {
                                Text(stringResource(R.string.model_action_change_projector))
                            }
                            if (state.projector.isNotEmpty()) {
                                TextButton(
                                    onClick = { callbacks?.onDetachProjector(activeSavedModel.id) },
                                    enabled = !state.busy,
                                    modifier = Modifier.minimumInteractiveComponentSize(),
                                    shape = MaterialTheme.shapes.medium,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    colors = StillwaterControls.dangerTextColors(),
                                ) {
                                    Text(stringResource(R.string.model_action_detach_projector))
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    Text(
                        settingsSummary,
                        style = type.mono,
                        color = atlas.inkMuted,
                    )
                    if (state.loading || state.unloading) {
                        Spacer(Modifier.height(space.space3))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(space.space2),
                        ) {
                            CircularProgressIndicator(
                                Modifier.size(16.dp),
                                color = if (state.loading) atlas.accent else atlas.inkMuted,
                                trackColor = atlas.border,
                                strokeWidth = 2.dp,
                            )
                            Text(
                                text = stringResource(
                                    if (state.loading) R.string.model_auto_loading_status
                                    else R.string.model_unloading_status,
                                ),
                                style = type.bodySmall,
                                color = if (state.loading) atlas.accent else atlas.inkMuted,
                            )
                        }
                    }
                    Spacer(Modifier.height(space.space3))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(space.space2),
                        verticalArrangement = Arrangement.spacedBy(space.space2),
                    ) {
                        OutlinedButton(
                            onClick = { reload.run() },
                            enabled = canReload,
                            modifier = Modifier.minimumInteractiveComponentSize(),
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(
                                1.dp,
                                when {
                                    state.loading -> atlas.accent
                                    canReload -> atlas.borderStrong
                                    else -> atlas.border
                                },
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            colors = StillwaterControls.outlinedColors(),
                        ) {
                            if (state.loading) {
                                CircularProgressIndicator(
                                    Modifier.size(14.dp),
                                    color = atlas.accent,
                                    trackColor = atlas.border,
                                    strokeWidth = 1.8.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(
                                when {
                                    state.loading -> stringResource(R.string.loading_model)
                                    state.failed -> stringResource(R.string.retry_load)
                                    state.loaded -> stringResource(R.string.reload_model)
                                    else -> stringResource(R.string.load_model)
                                },
                            )
                        }
                        OutlinedButton(
                            onClick = { unload.run() },
                            enabled = canUnload,
                            modifier = Modifier.minimumInteractiveComponentSize(),
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, if (canUnload) atlas.borderStrong else atlas.border),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            colors = StillwaterControls.outlinedColors(),
                        ) {
                            if (state.unloading) {
                                CircularProgressIndicator(
                                    Modifier.size(14.dp),
                                    color = atlas.inkMuted,
                                    trackColor = atlas.border,
                                    strokeWidth = 1.8.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(
                                when {
                                    state.unloading -> stringResource(R.string.unloading_model)
                                    state.loading -> stringResource(R.string.unload_model_loading)
                                    else -> stringResource(R.string.unload_model)
                                },
                            )
                        }
                        if (showSettingsAction) {
                            TextButton(
                                onClick = { settings.run() },
                                enabled = !state.busy,
                                modifier = Modifier.minimumInteractiveComponentSize(),
                                shape = MaterialTheme.shapes.medium,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                colors = StillwaterControls.textButtonColors(),
                            ) { Text(stringResource(R.string.settings_title)) }
                        }
                    }
                }

                // 2. Startup Default Banner & Mode Selector
                if (callbacks != null) {
                    val defaultModel = snap.defaultModel()
                    val defaultProj = defaultModel?.let { snap.resolveEffectiveProjector(it) }
                    val defaultDesc = when {
                        defaultModel == null -> stringResource(R.string.startup_default_none)
                        defaultProj == null -> defaultModel.displayName
                        else -> stringResource(
                            R.string.startup_default_with_projector,
                            defaultModel.displayName,
                            defaultProj.displayName,
                        )
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(atlas.surface, MaterialTheme.shapes.medium)
                            .border(1.dp, atlas.borderSubtle, MaterialTheme.shapes.medium)
                            .padding(space.space4),
                    ) {
                        Text(
                            text = stringResource(R.string.startup_default_heading),
                            style = type.label,
                            color = atlas.accent,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.startup_default_summary, defaultDesc),
                            style = type.body,
                            color = atlas.ink,
                        )
                        Spacer(Modifier.height(space.space2))
                        val pinnedSelected =
                            snap.startupDefaultMode == ModelLibraryStore.StartupDefaultMode.PINNED
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(space.space2),
                            verticalArrangement = Arrangement.spacedBy(space.space2),
                        ) {
                            ModeToggleChip(
                                text = stringResource(R.string.startup_mode_pinned),
                                selected = pinnedSelected,
                                enabled = !state.busy,
                                onClick = {
                                    callbacks?.onSetStartupDefaultMode(
                                        ModelLibraryStore.StartupDefaultMode.PINNED,
                                    )
                                },
                            )
                            ModeToggleChip(
                                text = stringResource(R.string.startup_mode_last_loaded),
                                selected = !pinnedSelected,
                                enabled = !state.busy,
                                onClick = {
                                    callbacks?.onSetStartupDefaultMode(
                                        ModelLibraryStore.StartupDefaultMode.LAST_LOADED,
                                    )
                                },
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(
                                if (pinnedSelected) R.string.startup_mode_hint_pinned
                                else R.string.startup_mode_hint_last_loaded,
                            ),
                            style = type.bodySmall,
                            color = atlas.inkMuted,
                        )
                    }
                }

                // 3. Saved Models List
                if (callbacks != null) {
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(space.space2),
                    ) {
                        val totalCopySize = ModelLibraryStore.formatSize(snap.totalImportedBytes())
                        Text(
                            text = if (totalCopySize.isNotEmpty()) {
                                stringResource(
                                    R.string.saved_models_heading_with_size,
                                    snap.models.size,
                                    totalCopySize,
                                )
                            } else {
                                stringResource(R.string.saved_models_heading, snap.models.size)
                            },
                            style = type.label,
                            color = atlas.accent,
                        )
                        if (snap.models.isEmpty()) {
                            Text(
                                text = stringResource(R.string.saved_models_empty),
                                style = type.bodySmall,
                                color = atlas.inkMuted,
                            )
                        } else {
                            snap.models.forEach { saved ->
                                val isLoaded = state.loaded && lib.activeModelKey.isNotEmpty()
                                    && saved.pathOrUri == lib.activeModelKey
                                val isDefault = saved.id == snap.defaultModelId
                                val effProj = snap.resolveEffectiveProjector(saved)
                                val autoMatched = snap.isAutoMatchedProjector(saved)
                                val modality = snap.effectiveModalityFor(saved)
                                SavedModelCard(
                                    model = saved,
                                    effectiveProjector = effProj,
                                    autoMatched = autoMatched,
                                    modality = modality,
                                    isLoaded = isLoaded,
                                    isDefault = isDefault,
                                    busy = state.busy,
                                    onLoad = { callbacks?.onLoadSavedModel(saved.id) },
                                    onSetDefault = { callbacks?.onSetDefaultModel(saved.id) },
                                    onPickProjector = { callbacks?.onOpenProjectorPicker(saved.id) },
                                    onRemove = { callbacks?.onRemoveSavedModel(saved.id) },
                                )
                            }
                        }
                    }
                }

                // 4. Collapsible Saved Projectors Pool
                if (callbacks != null && snap.projectors.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(space.space2),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.saved_projectors_heading,
                                    snap.projectors.size,
                                ),
                                style = type.label,
                                color = atlas.accent,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { projectorsExpanded = !projectorsExpanded },
                                modifier = Modifier.minimumInteractiveComponentSize(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                colors = StillwaterControls.textButtonColors(),
                            ) {
                                Text(
                                    if (projectorsExpanded) {
                                        stringResource(R.string.saved_projectors_toggle_hide)
                                    } else {
                                        stringResource(
                                            R.string.saved_projectors_toggle_show,
                                            snap.projectors.size,
                                        )
                                    },
                                )
                            }
                        }
                        if (projectorsExpanded) {
                            snap.projectors.forEach { proj ->
                                val usedBy = remember(snap, proj) {
                                    snap.models
                                        .filter { snap.resolveEffectiveProjector(it)?.id == proj.id }
                                        .map { it.displayName }
                                }
                                SavedProjectorCard(
                                    projector = proj,
                                    pairedModelNames = usedBy,
                                    canPair = snap.models.isNotEmpty(),
                                    busy = state.busy,
                                    onPair = { callbacks?.onAssignProjector(proj.id) },
                                    onRemove = { callbacks?.onRemoveSavedProjector(proj.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ModeToggleChip(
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

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun SavedModelCard(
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

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun SavedProjectorCard(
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
    private fun modalityString(modality: ModelLibraryStore.Modality): String {
        return when (modality) {
            ModelLibraryStore.Modality.OMNI -> stringResource(R.string.model_modality_omni)
            ModelLibraryStore.Modality.VISION -> stringResource(R.string.model_modality_vision)
            ModelLibraryStore.Modality.AUDIO -> stringResource(R.string.model_modality_audio)
            ModelLibraryStore.Modality.TEXT -> stringResource(R.string.model_modality_text)
        }
    }
}
