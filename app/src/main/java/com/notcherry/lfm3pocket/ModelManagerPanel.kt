package com.notcherry.lfm3pocket

import android.app.AlertDialog
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import com.notcherry.lfm3pocket.ui.theme.atlasColors
import com.notcherry.lfm3pocket.ui.theme.atlasSpacing
import com.notcherry.lfm3pocket.ui.theme.atlasTypography

/**
 * Unified Models & Projectors Hub using the **2A Pill & Hairline** standard:
 * pure `#0E0E0C` canvas, muted uppercase kickers, flat Settings-list rows,
 * zero nested cards, and zero decorative glyphs.
 */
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

    private var settingsSummary by mutableStateOf(context.getString(R.string.inference_settings_loading))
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

    private fun showStartupModeChooser(current: ModelLibraryStore.StartupDefaultMode) {
        val items = arrayOf(
            context.getString(R.string.startup_mode_pinned),
            context.getString(R.string.startup_mode_last_loaded),
        )
        val checked = if (current == ModelLibraryStore.StartupDefaultMode.PINNED) 0 else 1
        StillwaterUi.showDialog(
            AlertDialog.Builder(context)
                .setTitle(R.string.model_row_startup_mode)
                .setSingleChoiceItems(items, checked) { dialog, which ->
                    val next = if (which == 0) {
                        ModelLibraryStore.StartupDefaultMode.PINNED
                    } else {
                        ModelLibraryStore.StartupDefaultMode.LAST_LOADED
                    }
                    callbacks?.onSetStartupDefaultMode(next)
                    dialog.dismiss()
                }
                .setNegativeButton(R.string.cancel, null),
        )
    }

    @Composable
    override fun Content() {
        PocketTheme {
            val state = selection
            val lib = libraryState
            val snap = lib.snapshot
            val space = MaterialTheme.atlasSpacing
            val activeSavedModel = remember(snap, lib.activeModelKey, state.model) {
                if (lib.activeModelKey.isNotEmpty()) snap.findModelByPathOrUri(lib.activeModelKey)
                else snap.defaultModel()
            }
            val showActiveBlock = state.model.isNotEmpty() || snap.models.isNotEmpty() ||
                state.loading || state.unloading || state.failed

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(space.space4),
            ) {
                if (showActiveBlock) {
                    ActiveModelSection(state, activeSavedModel, snap.defaultModelId)
                }
                if (callbacks != null) {
                    StartupDefaultSection(
                        snap = snap,
                        busy = state.busy,
                        onOpenModeChooser = { showStartupModeChooser(snap.startupDefaultMode) },
                    )
                    SavedModelsSection(snap, lib.activeModelKey, state.loaded, state.busy)
                    if (snap.projectors.isNotEmpty()) {
                        SavedProjectorsSection(snap, state.busy)
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun ActiveModelSection(
        state: Selection,
        activeSavedModel: ModelLibraryStore.SavedModel?,
        defaultModelId: String,
    ) {
        val atlas = MaterialTheme.atlasColors
        val type = MaterialTheme.atlasTypography
        val space = MaterialTheme.atlasSpacing
        val modelName = state.model.ifEmpty { stringResource(R.string.model_none_selected) }
        val projectorName = state.projector.ifEmpty { stringResource(R.string.projector_none) }
        val canReload = !state.busy && !state.loading && !state.unloading && state.model.isNotEmpty()
        val canUnload = !state.busy && !state.loading && !state.unloading && state.loaded
        val activeIsDefault = activeSavedModel != null && activeSavedModel.id == defaultModelId

        Column(Modifier.fillMaxWidth()) {
            ActiveStatusHeader(state.loading, state.unloading, state.loaded, state.failed, activeIsDefault)
            Spacer(Modifier.height(space.space2))
            Text(stringResource(R.string.model_label, modelName), style = type.title, color = atlas.ink)
            Spacer(Modifier.height(space.space1))
            Text(stringResource(R.string.projector_label, projectorName), style = type.bodySmall, color = atlas.inkSoft)
            Spacer(Modifier.height(space.space1))
            Text(settingsSummary, style = type.mono, color = atlas.inkMuted)
            if (state.loading || state.unloading) {
                Spacer(Modifier.height(space.space2))
                ActiveProgressRow(state.loading)
            }
            ActiveActionsRow(state, canReload, canUnload, activeSavedModel)
            Spacer(Modifier.height(space.space1))
            HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
        }
    }

    @Composable
    private fun ActiveActionsRow(
        state: Selection,
        canReload: Boolean,
        canUnload: Boolean,
        activeSavedModel: ModelLibraryStore.SavedModel?,
    ) {
        val atlas = MaterialTheme.atlasColors
        val reloadRes = when {
            state.loading -> R.string.loading_model
            state.failed -> R.string.retry_load
            state.loaded -> R.string.reload_model
            else -> R.string.load_model
        }
        val unloadRes = when {
            state.unloading -> R.string.unloading_model
            state.loading -> R.string.unload_model_loading
            else -> R.string.unload_model
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.atlasSpacing.space4),
            verticalArrangement = Arrangement.Center,
        ) {
            LedgerTextButton(stringResource(reloadRes), { reload.run() }, canReload)
            LedgerTextButton(stringResource(unloadRes), { unload.run() }, canUnload, atlas.inkSoft)
            if (activeSavedModel != null && callbacks != null) {
                LedgerTextButton(
                    stringResource(R.string.model_action_change_projector),
                    { callbacks?.onOpenProjectorPicker(activeSavedModel.id) },
                    !state.busy,
                    atlas.inkSoft,
                )
                if (state.projector.isNotEmpty()) {
                    LedgerTextButton(
                        stringResource(R.string.model_action_detach_projector),
                        { callbacks?.onDetachProjector(activeSavedModel.id) },
                        !state.busy,
                        danger = true,
                    )
                }
            }
            if (showSettingsAction) {
                LedgerTextButton(stringResource(R.string.settings_title), { settings.run() }, !state.busy)
            }
        }
    }

    @Composable
    private fun SavedModelsSection(
        snap: ModelLibraryStore.Snapshot,
        activeModelKey: String,
        loaded: Boolean,
        busy: Boolean,
    ) {
        val atlas = MaterialTheme.atlasColors
        val space = MaterialTheme.atlasSpacing
        val totalCopySize = ModelLibraryStore.formatSize(snap.totalImportedBytes())
        val heading = if (totalCopySize.isNotEmpty()) {
            stringResource(R.string.saved_models_heading_with_size, snap.models.size, totalCopySize)
        } else {
            stringResource(R.string.saved_models_heading, snap.models.size)
        }
        Column(Modifier.fillMaxWidth()) {
            LedgerKicker(heading)
            if (snap.models.isEmpty()) {
                Spacer(Modifier.height(space.space2))
                Text(
                    stringResource(R.string.saved_models_empty),
                    style = MaterialTheme.atlasTypography.bodySmall,
                    color = atlas.inkMuted,
                )
                Spacer(Modifier.height(space.space3))
                HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
            } else {
                snap.models.forEach { saved ->
                    SavedModelCard(
                        model = saved,
                        effectiveProjector = snap.resolveEffectiveProjector(saved),
                        autoMatched = snap.isAutoMatchedProjector(saved),
                        modality = snap.effectiveModalityFor(saved),
                        isLoaded = loaded && activeModelKey.isNotEmpty() && saved.pathOrUri == activeModelKey,
                        isDefault = saved.id == snap.defaultModelId,
                        busy = busy,
                        onLoad = { callbacks?.onLoadSavedModel(saved.id) },
                        onSetDefault = { callbacks?.onSetDefaultModel(saved.id) },
                        onPickProjector = { callbacks?.onOpenProjectorPicker(saved.id) },
                        onRemove = { callbacks?.onRemoveSavedModel(saved.id) },
                    )
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun SavedProjectorsSection(snap: ModelLibraryStore.Snapshot, busy: Boolean) {
        var expanded by remember { mutableStateOf(true) }
        val atlas = MaterialTheme.atlasColors
        Column(Modifier.fillMaxWidth()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.Center,
            ) {
                LedgerKicker(stringResource(R.string.saved_projectors_heading, snap.projectors.size))
                val toggleLabel = if (expanded) {
                    stringResource(R.string.saved_projectors_toggle_hide)
                } else {
                    stringResource(R.string.saved_projectors_toggle_show, snap.projectors.size)
                }
                LedgerTextButton(toggleLabel, { expanded = !expanded }, color = atlas.inkSoft)
            }
            if (expanded) {
                snap.projectors.forEach { proj ->
                    val usedBy = remember(snap, proj) {
                        snap.models.filter { snap.resolveEffectiveProjector(it)?.id == proj.id }.map { it.displayName }
                    }
                    SavedProjectorCard(
                        projector = proj,
                        pairedModelNames = usedBy,
                        canPair = snap.models.isNotEmpty(),
                        busy = busy,
                        onPair = { callbacks?.onAssignProjector(proj.id) },
                        onRemove = { callbacks?.onRemoveSavedProjector(proj.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun StartupDefaultSection(
    snap: ModelLibraryStore.Snapshot,
    busy: Boolean,
    onOpenModeChooser: () -> Unit,
) {
    val defaultValue = snap.defaultModel()?.displayName ?: stringResource(R.string.model_row_startup_none)
    val pinnedSelected = snap.startupDefaultMode == ModelLibraryStore.StartupDefaultMode.PINNED
    Column(Modifier.fillMaxWidth()) {
        LedgerKicker(stringResource(R.string.model_row_startup_heading))
        LedgerRow(label = stringResource(R.string.model_row_startup_default), value = defaultValue)
        LedgerRow(
            label = stringResource(R.string.model_row_startup_mode),
            value = stringResource(
                if (pinnedSelected) R.string.startup_mode_pinned else R.string.startup_mode_last_loaded,
            ),
            subtitle = stringResource(
                if (pinnedSelected) R.string.startup_mode_hint_pinned
                else R.string.startup_mode_hint_last_loaded,
            ),
            enabled = !busy,
            onClick = onOpenModeChooser,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveStatusHeader(
    loading: Boolean,
    unloading: Boolean,
    loaded: Boolean,
    failed: Boolean,
    activeIsDefault: Boolean,
) {
    val atlas = MaterialTheme.atlasColors
    val type = MaterialTheme.atlasTypography
    val space = MaterialTheme.atlasSpacing
    val dotColor = when {
        loading -> atlas.accent
        loaded -> atlas.ok
        failed -> atlas.danger
        else -> atlas.inkMuted
    }
    val statusRes = when {
        loading -> R.string.loading_short
        unloading -> R.string.unloading_model
        loaded -> R.string.model_status_loaded
        failed -> R.string.model_status_failed
        else -> R.string.model_status_unloaded
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center,
    ) {
        LedgerKicker(stringResource(R.string.model_row_active_heading))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(space.space2),
        ) {
            Box(Modifier.size(8.dp).background(dotColor, CircleShape))
            Text(stringResource(statusRes), style = type.bodySmall, color = dotColor)
            if (activeIsDefault) {
                Text(
                    "· " + stringResource(R.string.model_badge_default),
                    style = type.bodySmall,
                    color = atlas.inkSoft,
                )
            }
        }
    }
}

@Composable
private fun ActiveProgressRow(loading: Boolean) {
    val atlas = MaterialTheme.atlasColors
    val space = MaterialTheme.atlasSpacing
    val color = if (loading) atlas.accent else atlas.inkMuted
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(space.space2),
    ) {
        CircularProgressIndicator(
            Modifier.size(16.dp),
            color = color,
            trackColor = atlas.border,
            strokeWidth = 2.dp,
        )
        Text(
            text = stringResource(
                if (loading) R.string.model_auto_loading_status
                else R.string.model_unloading_status,
            ),
            style = MaterialTheme.atlasTypography.bodySmall,
            color = color,
        )
    }
}
