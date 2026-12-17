package com.notcherry.lfm3pocket

import android.widget.Button
import android.widget.LinearLayout

/** Settings scroll section hosting the unified [ModelManagerPanel] hub and GGUF pickers. */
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

    fun mount(configuration: LinearLayout, accent: Int) {
        val card = StillwaterUi.settingsCard(configuration, ui.getString(R.string.model_heading))

        val manager = ModelManagerPanel(
            ui.settingsActivity(),
            deps.reloadSelectedModel,
            deps.unloadSelectedModel,
            deps.showInferenceSettings,
            false,
        )
        modelManager = manager
        manager.setLibraryCallbacks(deps.libraryCallbacks)
        card.addView(manager, LinearLayout.LayoutParams(-1, -2))

        StillwaterUi.settingsDivider(card)
        mountRecommendedCard(card)

        val addHeading = ui.label(ui.getString(R.string.add_gguf_heading), 12, accent)
        addHeading.typeface = StillwaterUi.sansMedium(ui.settingsActivity())
        addHeading.letterSpacing = 0.12f
        StillwaterReadable.prepareWrappingLabel(addHeading)
        card.addView(addHeading)

        StillwaterUi.settingsHelp(card, ui.getString(R.string.add_gguf_help))

        val openModel = ui.button(ui.getString(R.string.open_model_from_storage))
        openModelUriButton = openModel
        openModel.id = R.id.open_model_uri
        StillwaterUi.accentOutlined(openModel)
        openModel.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        openModel.setOnClickListener { deps.openModelUri.run() }

        val openProjector = ui.button(ui.getString(R.string.open_projector_from_storage))
        openProjectorUriButton = openProjector
        openProjector.id = R.id.open_projector_uri
        StillwaterUi.outlined(openProjector)
        openProjector.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        openProjector.setOnClickListener { deps.openProjectorUri.run() }
        StillwaterReadable.addFlexibleButtonRow(
            card,
            ui.settingsActivity(),
            50,
            openModel,
            openProjector,
        )

        val importModel = ui.button(ui.getString(R.string.import_model))
        modelButton = importModel
        importModel.id = R.id.import_model
        StillwaterUi.outlined(importModel)
        importModel.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        importModel.setOnClickListener { deps.pickModel.run() }

        val importProjector = ui.button(ui.getString(R.string.import_projector))
        mmprojButton = importProjector
        importProjector.id = R.id.import_projector
        StillwaterUi.outlined(importProjector)
        importProjector.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        importProjector.setOnClickListener { deps.pickMmproj.run() }
        StillwaterReadable.addFlexibleButtonRow(
            card,
            ui.settingsActivity(),
            50,
            importModel,
            importProjector,
        )
    }

    private fun mountRecommendedCard(card: LinearLayout) {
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
        card.addView(host, LinearLayout.LayoutParams(-1, -2))
        StillwaterUi.settingsDivider(card)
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
