package com.notcherry.lfm3pocket

import android.widget.Button
import android.widget.LinearLayout

/**
 * Settings → Model screen using the **2A Pill & Hairline** standard:
 * pure `#0E0E0C` canvas (no outer card, no nested boxes, no 2×2 button grid),
 * one-tap download promoted to the top when no model is installed yet,
 * flat Settings-list ledger rows for GGUF link/import actions, and a quiet
 * bottom privacy/license footnote.
 */
@Suppress("LongParameterList")
class ModelImportSettingsSection(
    private val ui: SettingsUiFactory,
    private val deps: Deps,
) {
    class Deps(
        @JvmField val pickModel: Runnable,
        @JvmField val pickMmproj: Runnable,
        @JvmField val openModelUri: Runnable,
        @JvmField val openProjectorUri: Runnable,
        @JvmField val reloadSelectedModel: Runnable,
        @JvmField val unloadSelectedModel: Runnable,
        @JvmField val showInferenceSettings: Runnable,
        @JvmField val libraryCallbacks: ModelManagerPanel.LibraryCallbacks,
    )

    private var modelButton: Button? = null
    private var mmprojButton: Button? = null
    private var openModelUriButton: Button? = null
    private var openProjectorUriButton: Button? = null
    private var modelManager: ModelManagerPanel? = null

    fun mount(configuration: LinearLayout, @Suppress("UNUSED_PARAMETER") accent: Int) {
        val section = StillwaterUi.settingsFlatSection(configuration, ui.getString(R.string.model_heading))

        // Lead directly with the borderless 2A one-tap download prompt (no scrolling past empty boxes).
        mountRecommendedPrompt(section)

        val manager = ModelManagerPanel(
            ui.settingsActivity(),
            deps.reloadSelectedModel,
            deps.unloadSelectedModel,
            deps.showInferenceSettings,
            false,
        )
        modelManager = manager
        manager.setLibraryCallbacks(deps.libraryCallbacks)
        val managerLp = LinearLayout.LayoutParams(-1, -2)
        managerLp.topMargin = ui.dp(12)
        section.addView(manager, managerLp)

        val addHeading = StillwaterUi.settingsMutedKickerView(
            ui.settingsActivity(),
            ui.getString(R.string.add_gguf_heading),
        )
        val addLp = LinearLayout.LayoutParams(-1, -2)
        addLp.topMargin = ui.dp(16)
        section.addView(addHeading, addLp)

        val linkTag = ui.getString(R.string.model_row_link_tag)
        val copyTag = ui.getString(R.string.model_row_copy_tag)

        val openModel = ui.button(ui.getString(R.string.open_model_from_storage))
        openModelUriButton = openModel
        openModel.id = R.id.open_model_uri
        openModel.setOnClickListener { deps.openModelUri.run() }
        StillwaterUi.settingsLedgerRowButton(section, openModel, linkTag)

        val openProjector = ui.button(ui.getString(R.string.open_projector_from_storage))
        openProjectorUriButton = openProjector
        openProjector.id = R.id.open_projector_uri
        openProjector.setOnClickListener { deps.openProjectorUri.run() }
        StillwaterUi.settingsLedgerRowButton(section, openProjector, linkTag)

        val importModel = ui.button(ui.getString(R.string.import_model))
        modelButton = importModel
        importModel.id = R.id.import_model
        importModel.setOnClickListener { deps.pickModel.run() }
        StillwaterUi.settingsLedgerRowButton(section, importModel, copyTag)

        val importProjector = ui.button(ui.getString(R.string.import_projector))
        mmprojButton = importProjector
        importProjector.id = R.id.import_projector
        importProjector.setOnClickListener { deps.pickMmproj.run() }
        StillwaterUi.settingsLedgerRowButton(section, importProjector, copyTag)

        StillwaterUi.settingsFootnote(
            section,
            ui.getString(R.string.add_gguf_help),
        )
    }

    private fun mountRecommendedPrompt(section: LinearLayout) {
        val host = androidx.compose.ui.platform.ComposeView(ui.settingsActivity()).apply {
            setContent {
                com.notcherry.lfm3pocket.ui.theme.PocketTheme {
                    RecommendedModelCard(
                        packageName = ui.settingsActivity().packageName,
                        onOpenSettings = null,
                    )
                }
            }
        }
        section.addView(host, LinearLayout.LayoutParams(-1, -2))
        StillwaterUi.settingsDivider(section)
    }

    fun paintImportButtons(busy: Boolean) {
        modelButton?.isEnabled = !busy
        mmprojButton?.isEnabled = !busy
        openModelUriButton?.isEnabled = !busy
        openProjectorUriButton?.isEnabled = !busy
    }

    @Suppress("LongParameterList")
    fun paintModelManager(
        inferenceSummary: String,
        modelLabel: String,
        projectorLabel: String,
        busy: Boolean,
        modelLoaded: Boolean,
        selectionFailed: Boolean,
        modelLoading: Boolean,
        modelUnloading: Boolean,
        librarySnapshot: ModelLibraryStore.Snapshot?,
        activeModelKey: String?,
    ) {
        val manager = modelManager ?: return
        manager.showSettings(inferenceSummary)
        manager.updateSelection(
            modelLabel,
            projectorLabel,
            busy,
            modelLoaded,
            selectionFailed,
            modelLoading,
            modelUnloading,
        )
        if (librarySnapshot != null) {
            manager.updateLibrary(librarySnapshot, activeModelKey ?: "")
        }
    }
}
