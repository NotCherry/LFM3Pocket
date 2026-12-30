package com.notcherry.lfm3pocket

import android.app.AlertDialog
import android.content.Context
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import java.util.Locale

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

    @Suppress("LongMethod", "CyclomaticComplexMethod")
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
            val hasAnyModel = state.model.isNotEmpty() || snap.models.isNotEmpty()
            val showActiveBlock = hasAnyModel || state.loading || state.unloading || state.failed
            var projectorsExpanded by remember { mutableStateOf(true) }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(space.space4),
            ) {
                // 1. Active Model (open typographic block; omitted when 0 models so Download leads cleanly)
                if (showActiveBlock) {
                    Column(Modifier.fillMaxWidth()) {
                        val dotColor = when {
                            state.loading -> atlas.accent
                            state.loaded -> atlas.ok
                            state.failed -> atlas.danger
                            else -> atlas.inkMuted
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            LedgerKicker(
                                text = stringResource(R.string.model_row_active_heading),
                                modifier = Modifier.weight(1f),
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(Modifier.size(6.dp).background(dotColor, CircleShape))
                                Text(
                                    text = when {
                                        state.loading -> stringResource(R.string.loading_short)
                                        state.unloading -> stringResource(R.string.unloading_model)
                                        state.loaded -> stringResource(R.string.model_status_loaded)
                                        state.failed -> stringResource(R.string.model_status_failed)
                                        else -> stringResource(R.string.model_status_unloaded)
                                    },
                                    style = type.bodySmall,
                                    color = dotColor,
                                )
                                if (activeIsDefault) {
                                    Text(
                                        text = "· " + stringResource(R.string.model_badge_default),
                                        style = type.bodySmall,
                                        color = atlas.inkSoft,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(text = modelName, style = type.title, color = atlas.ink)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.projector_label, projectorName),
                            style = type.bodySmall,
                            color = atlas.inkSoft,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(text = settingsSummary, style = type.mono, color = atlas.inkMuted)
                        if (state.loading || state.unloading) {
                            Spacer(Modifier.height(space.space2))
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
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(space.space3),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            TextButton(
                                onClick = { reload.run() },
                                enabled = canReload,
                                modifier = Modifier.minimumInteractiveComponentSize().heightIn(min = 48.dp),
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
                                colors = StillwaterControls.textButtonColors(),
                            ) {
                                Text(
                                    when {
                                        state.loading -> stringResource(R.string.loading_model)
                                        state.failed -> stringResource(R.string.retry_load)
                                        state.loaded -> stringResource(R.string.reload_model)
                                        else -> stringResource(R.string.load_model)
                                    },
                                )
                            }
                            TextButton(
                                onClick = { unload.run() },
                                enabled = canUnload,
                                modifier = Modifier.minimumInteractiveComponentSize().heightIn(min = 48.dp),
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
                                colors = StillwaterControls.textButtonColors(),
                            ) {
                                Text(
                                    when {
                                        state.unloading -> stringResource(R.string.unloading_model)
                                        state.loading -> stringResource(R.string.unload_model_loading)
                                        else -> stringResource(R.string.unload_model)
                                    },
                                    color = if (canUnload) atlas.inkSoft else atlas.inkDisabled,
                                )
                            }
                            if (activeSavedModel != null && callbacks != null) {
                                TextButton(
                                    onClick = { callbacks?.onOpenProjectorPicker(activeSavedModel.id) },
                                    enabled = !state.busy,
                                    modifier = Modifier.minimumInteractiveComponentSize().heightIn(min = 48.dp),
                                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
                                    colors = StillwaterControls.textButtonColors(),
                                ) {
                                    Text(
                                        stringResource(R.string.model_action_change_projector),
                                        color = if (!state.busy) atlas.inkSoft else atlas.inkDisabled,
                                    )
                                }
                                if (state.projector.isNotEmpty()) {
                                    TextButton(
                                        onClick = { callbacks?.onDetachProjector(activeSavedModel.id) },
                                        enabled = !state.busy,
                                        modifier = Modifier.minimumInteractiveComponentSize().heightIn(min = 48.dp),
                                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
                                        colors = StillwaterControls.dangerTextColors(),
                                    ) {
                                        Text(stringResource(R.string.model_action_detach_projector))
                                    }
                                }
                            }
                            if (showSettingsAction) {
                                TextButton(
                                    onClick = { settings.run() },
                                    enabled = !state.busy,
                                    modifier = Modifier.minimumInteractiveComponentSize().heightIn(min = 48.dp),
                                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
                                    colors = StillwaterControls.textButtonColors(),
                                ) {
                                    Text(stringResource(R.string.settings_title))
                                }
                            }
                        }
                        Spacer(Modifier.height(space.space1))
                        HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
                    }
                }

                // 2. Startup Default (flat Settings-list rows, zero gold button spam!)
                if (callbacks != null) {
                    val defaultModel = snap.defaultModel()
                    val defaultValue = defaultModel?.displayName ?: stringResource(R.string.model_row_startup_none)
                    val pinnedSelected =
                        snap.startupDefaultMode == ModelLibraryStore.StartupDefaultMode.PINNED
                    Column(Modifier.fillMaxWidth()) {
                        LedgerKicker(stringResource(R.string.model_row_startup_heading))
                        LedgerRow(
                            label = stringResource(R.string.model_row_startup_default),
                            value = defaultValue,
                        )
                        LedgerRow(
                            label = stringResource(R.string.model_row_startup_mode),
                            value = stringResource(
                                if (pinnedSelected) R.string.startup_mode_pinned
                                else R.string.startup_mode_last_loaded,
                            ),
                            subtitle = stringResource(
                                if (pinnedSelected) R.string.startup_mode_hint_pinned
                                else R.string.startup_mode_hint_last_loaded,
                            ),
                            enabled = !state.busy,
                            onClick = { showStartupModeChooser(snap.startupDefaultMode) },
                        )
                    }
                }

                // 3. Saved Models (flat hairline list)
                if (callbacks != null) {
                    Column(Modifier.fillMaxWidth()) {
                        val totalCopySize = ModelLibraryStore.formatSize(snap.totalImportedBytes())
                        val heading = if (totalCopySize.isNotEmpty()) {
                            stringResource(
                                R.string.saved_models_heading_with_size,
                                snap.models.size,
                                totalCopySize,
                            )
                        } else {
                            stringResource(R.string.saved_models_heading, snap.models.size)
                        }
                        LedgerKicker(heading)
                        if (snap.models.isEmpty()) {
                            Spacer(Modifier.height(space.space2))
                            Text(
                                text = stringResource(R.string.saved_models_empty),
                                style = type.bodySmall,
                                color = atlas.inkMuted,
                            )
                            Spacer(Modifier.height(space.space3))
                            HorizontalDivider(color = atlas.borderSubtle, thickness = 1.dp)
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
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            LedgerKicker(
                                text = stringResource(R.string.saved_projectors_heading, snap.projectors.size),
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { projectorsExpanded = !projectorsExpanded },
                                modifier = Modifier.minimumInteractiveComponentSize().heightIn(min = 48.dp),
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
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
                                    }.replaceFirstChar { it.lowercase(Locale.getDefault()) },
                                    color = atlas.inkSoft,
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
}
