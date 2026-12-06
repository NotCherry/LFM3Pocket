package com.notcherry.lfm3pocket

import android.app.Activity
import android.app.AlertDialog
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.function.Consumer

/**
 * Reusable Stillwater dialogs for switching saved models, pairing/detaching projectors,
 * and confirming library entry removal without bloating [MainActivity].
 */
object ModelQuickSwitcherDialog {

    interface SwitcherCallbacks {
        fun onLoadModel(modelId: String)
        fun onSetDefaultModel(modelId: String)
        fun onManageModels()
    }

    interface ProjectorLaunchHook {
        fun launch(externalUri: Boolean, targetModelId: String)
    }

    interface ProjectorPickerCallbacks {
        fun onSelectAuto(modelId: String)
        fun onSelectProjector(modelId: String, projectorId: String)
        fun onSelectTextOnly(modelId: String)
        fun onLinkNewProjector(modelId: String)
        fun onImportNewProjector(modelId: String)
    }

    @JvmStatic
    fun createHubCallbacks(
        activity: Activity,
        coordinator: ModelImportCoordinator,
        launchProjectorPicker: ProjectorLaunchHook,
    ): ModelManagerPanel.LibraryCallbacks = object : ModelManagerPanel.LibraryCallbacks {
        override fun onLoadSavedModel(modelId: String) = coordinator.loadSavedModel(modelId)

        override fun onSetDefaultModel(modelId: String) = coordinator.setStartupDefaultModel(modelId)

        override fun onSetStartupDefaultMode(mode: ModelLibraryStore.StartupDefaultMode) =
            coordinator.setStartupDefaultMode(mode)

        override fun onOpenProjectorPicker(modelId: String) {
            val snap = coordinator.librarySnapshot()
            val model = snap.findModelById(modelId) ?: return
            showProjectorPicker(
                activity = activity,
                model = model,
                compatible = snap.compatibleProjectorsFor(model),
                others = snap.incompatibleProjectorsFor(model),
                effective = snap.resolveEffectiveProjector(model),
                callbacks = object : ProjectorPickerCallbacks {
                    override fun onSelectAuto(modelId: String) =
                        coordinator.setModelProjector(modelId, ModelLibraryStore.ProjectorPreference.AUTO, "")

                    override fun onSelectProjector(modelId: String, projectorId: String) =
                        coordinator.setModelProjector(modelId, ModelLibraryStore.ProjectorPreference.EXPLICIT, projectorId)

                    override fun onSelectTextOnly(modelId: String) =
                        coordinator.setModelProjector(modelId, ModelLibraryStore.ProjectorPreference.TEXT_ONLY, "")

                    override fun onLinkNewProjector(modelId: String) =
                        launchProjectorPicker.launch(true, modelId)

                    override fun onImportNewProjector(modelId: String) =
                        launchProjectorPicker.launch(false, modelId)
                },
            )
        }

        override fun onDetachProjector(modelId: String) =
            coordinator.setModelProjector(modelId, ModelLibraryStore.ProjectorPreference.TEXT_ONLY, "")

        override fun onRemoveSavedModel(modelId: String) {
            val model = coordinator.librarySnapshot().findModelById(modelId)
            confirmRemoveModel(activity, model) { coordinator.removeSavedModel(modelId) }
        }

        override fun onAssignProjector(projectorId: String) {
            val snap = coordinator.librarySnapshot()
            val proj = snap.findProjectorById(projectorId)
            showAssignProjectorToModel(activity, proj, snap.models, Consumer { targetModelId ->
                coordinator.setModelProjector(
                    targetModelId,
                    ModelLibraryStore.ProjectorPreference.EXPLICIT,
                    projectorId,
                )
            })
        }

        override fun onRemoveSavedProjector(projectorId: String) {
            val proj = coordinator.librarySnapshot().findProjectorById(projectorId)
            confirmRemoveProjector(activity, proj) { coordinator.removeSavedProjector(projectorId) }
        }
    }

    @JvmStatic
    fun showForActivity(
        activity: Activity,
        coordinator: ModelImportCoordinator,
        runtime: ModelRuntime?,
        busy: Boolean,
        onManageModels: Runnable,
    ) {
        val snap = coordinator.librarySnapshot()
        val activeKey = runtime?.loadedModelKey().orEmpty()
        showModelSwitcher(
            activity = activity,
            snapshot = snap,
            loadedModelKey = activeKey,
            busy = busy,
            callbacks = object : SwitcherCallbacks {
                override fun onLoadModel(modelId: String) = coordinator.loadSavedModel(modelId)
                override fun onSetDefaultModel(modelId: String) = coordinator.setStartupDefaultModel(modelId)
                override fun onManageModels() = onManageModels.run()
            },
        )
    }

    @JvmStatic
    fun showModelSwitcher(
        activity: Activity?,
        snapshot: ModelLibraryStore.Snapshot,
        loadedModelKey: String?,
        busy: Boolean,
        callbacks: SwitcherCallbacks,
    ) {
        if (activity == null || activity.isFinishing || activity.isDestroyed) return

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 18), dp(activity, 10), dp(activity, 18), dp(activity, 8))
        }

        val defaultModel = snapshot.defaultModel()
        val defaultSummary = if (defaultModel == null) {
            activity.getString(R.string.startup_default_none)
        } else {
            val defProj = snapshot.resolveEffectiveProjector(defaultModel)
            if (defProj == null) {
                defaultModel.displayName
            } else {
                activity.getString(
                    R.string.startup_default_with_projector,
                    defaultModel.displayName,
                    defProj.displayName,
                )
            }
        }
        content.addView(
            label(
                activity,
                activity.getString(R.string.startup_default_summary, defaultSummary),
                13f,
                StillwaterUi.CANDLE,
                medium = true,
            ),
        )
        content.addView(
            label(
                activity,
                activity.getString(
                    if (snapshot.startupDefaultMode == ModelLibraryStore.StartupDefaultMode.LAST_LOADED) {
                        R.string.startup_mode_last_loaded
                    } else {
                        R.string.startup_mode_pinned
                    },
                ),
                12f,
                StillwaterUi.MUTED,
                medium = false,
            ).apply { setPadding(0, dp(activity, 2), 0, dp(activity, 12)) },
        )

        val scroll = ScrollView(activity)
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list, LinearLayout.LayoutParams(-1, -2))

        var dialog: AlertDialog? = null
        if (snapshot.models.isEmpty()) {
            list.addView(
                label(activity, activity.getString(R.string.model_switcher_empty), 14f, StillwaterUi.SOFT, false)
                    .apply { setPadding(0, dp(activity, 6), 0, dp(activity, 6)) },
            )
        } else {
            for (model in snapshot.models) {
                val isLoaded = !loadedModelKey.isNullOrEmpty() && model.pathOrUri == loadedModelKey
                val isDefault = model.id == snapshot.defaultModelId
                val effProj = snapshot.resolveEffectiveProjector(model)
                val mod = snapshot.effectiveModalityFor(model)

                val rowCard = cardBox(activity, isLoaded)
                val cardLp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(activity, 10) }

                rowCard.addView(label(activity, model.displayName, 15f, StillwaterUi.INK, true))

                val meta = buildString {
                    if (isLoaded) append(activity.getString(R.string.model_badge_loaded))
                    if (isDefault) {
                        if (isNotEmpty()) append(" · ")
                        append(activity.getString(R.string.model_badge_default))
                    }
                }
                if (meta.isNotEmpty()) {
                    rowCard.addView(
                        label(
                            activity,
                            meta,
                            12.5f,
                            if (isLoaded) StillwaterUi.OK else StillwaterUi.CANDLE,
                            medium = true,
                        ).apply { setPadding(0, dp(activity, 2), 0, 0) },
                    )
                }

                val projLabel = effProj?.displayName ?: activity.getString(R.string.projector_none)
                val sourceLabel = activity.getString(
                    if (model.source == ModelLibraryStore.Source.EXTERNAL_URI) {
                        R.string.model_source_link
                    } else {
                        R.string.model_source_copy
                    },
                )
                val sizeLabel = ModelLibraryStore.formatSize(model.sizeBytes)
                val details = buildString {
                    append(modalityLabel(activity, mod))
                    append(" · ")
                    append(sourceLabel)
                    if (sizeLabel.isNotEmpty()) {
                        append(" · ")
                        append(sizeLabel)
                    }
                    append('\n')
                    append(activity.getString(R.string.projector_label, projLabel))
                }
                rowCard.addView(
                    label(activity, details, 13f, StillwaterUi.SOFT, false)
                        .apply { setPadding(0, dp(activity, 4), 0, dp(activity, 8)) },
                )

                val loadBtn = actionButton(
                    activity,
                    activity.getString(if (isLoaded) R.string.reload_model else R.string.model_action_load),
                    accent = true,
                ).apply {
                    isEnabled = !busy
                    setOnClickListener {
                        dialog?.dismiss()
                        callbacks.onLoadModel(model.id)
                    }
                }

                if (!isDefault) {
                    val defBtn = actionButton(
                        activity,
                        activity.getString(R.string.model_action_set_default),
                        accent = false,
                    ).apply {
                        isEnabled = !busy
                        setOnClickListener {
                            dialog?.dismiss()
                            callbacks.onSetDefaultModel(model.id)
                        }
                    }
                    StillwaterReadable.addFlexibleButtonRow(rowCard, activity, 44, loadBtn, defBtn)
                } else {
                    StillwaterReadable.addFlexibleFullWidth(rowCard, loadBtn, 44)
                }
                list.addView(rowCard, cardLp)
            }
        }

        content.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        val builder = AlertDialog.Builder(activity)
            .setTitle(R.string.model_switcher_title)
            .setView(content)
            .setPositiveButton(R.string.model_switcher_manage) { _, _ -> callbacks.onManageModels() }
            .setNegativeButton(R.string.cancel, null)
        dialog = StillwaterUi.showDialog(builder)
    }

    @JvmStatic
    fun showProjectorPicker(
        activity: Activity?,
        model: ModelLibraryStore.SavedModel?,
        compatible: List<ModelLibraryStore.SavedProjector>,
        others: List<ModelLibraryStore.SavedProjector>,
        effective: ModelLibraryStore.SavedProjector?,
        callbacks: ProjectorPickerCallbacks,
    ) {
        if (activity == null || activity.isFinishing || activity.isDestroyed || model == null) return

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 18), dp(activity, 10), dp(activity, 18), dp(activity, 8))
        }
        val scroll = ScrollView(activity)
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list, LinearLayout.LayoutParams(-1, -2))

        var dialog: AlertDialog? = null

        if (compatible.isNotEmpty()) {
            val autoBtn = actionButton(
                activity,
                activity.getString(R.string.projector_picker_auto, compatible[0].displayName),
                accent = model.projectorPreference == ModelLibraryStore.ProjectorPreference.AUTO,
            ).apply {
                setOnClickListener {
                    dialog?.dismiss()
                    callbacks.onSelectAuto(model.id)
                }
            }
            addSpacerRow(activity, list, autoBtn)
        }

        for (proj in compatible) {
            val selected = effective != null && proj.id == effective.id &&
                model.projectorPreference == ModelLibraryStore.ProjectorPreference.EXPLICIT
            val title = "${proj.displayName} · ${modalityLabel(activity, proj.modality)} (${activity.getString(R.string.projector_picker_compatible)})"
            val btn = actionButton(activity, title, accent = selected).apply {
                setOnClickListener {
                    dialog?.dismiss()
                    callbacks.onSelectProjector(model.id, proj.id)
                }
            }
            addSpacerRow(activity, list, btn)
        }

        for (proj in others) {
            val selected = effective != null && proj.id == effective.id &&
                model.projectorPreference == ModelLibraryStore.ProjectorPreference.EXPLICIT
            val title = "${proj.displayName} · ${modalityLabel(activity, proj.modality)} (${activity.getString(R.string.projector_picker_other_family)})"
            val btn = actionButton(activity, title, accent = selected).apply {
                setOnClickListener {
                    dialog?.dismiss()
                    callbacks.onSelectProjector(model.id, proj.id)
                }
            }
            addSpacerRow(activity, list, btn)
        }

        val textOnlySelected = model.projectorPreference == ModelLibraryStore.ProjectorPreference.TEXT_ONLY ||
            (effective == null && compatible.isEmpty())
        val noneBtn = actionButton(
            activity,
            activity.getString(R.string.projector_picker_none),
            accent = textOnlySelected,
        ).apply {
            setOnClickListener {
                dialog?.dismiss()
                callbacks.onSelectTextOnly(model.id)
            }
        }
        addSpacerRow(activity, list, noneBtn)

        val divider = View(activity).apply { setBackgroundColor(StillwaterUi.BORDER_SUBTLE) }
        val divLp = LinearLayout.LayoutParams(-1, maxOf(1, dp(activity, 1))).apply {
            topMargin = dp(activity, 6)
            bottomMargin = dp(activity, 10)
        }
        list.addView(divider, divLp)

        val linkBtn = actionButton(activity, activity.getString(R.string.projector_picker_link_new), false).apply {
            setOnClickListener {
                dialog?.dismiss()
                callbacks.onLinkNewProjector(model.id)
            }
        }
        addSpacerRow(activity, list, linkBtn)

        val importBtn = actionButton(activity, activity.getString(R.string.projector_picker_import_new), false).apply {
            setOnClickListener {
                dialog?.dismiss()
                callbacks.onImportNewProjector(model.id)
            }
        }
        addSpacerRow(activity, list, importBtn)

        content.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        val builder = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.projector_picker_title, model.displayName))
            .setView(content)
            .setNegativeButton(R.string.cancel, null)
        dialog = StillwaterUi.showDialog(builder)
    }

    @JvmStatic
    fun showAssignProjectorToModel(
        activity: Activity?,
        projector: ModelLibraryStore.SavedProjector?,
        models: List<ModelLibraryStore.SavedModel>,
        onSelectModel: Consumer<String>,
    ) {
        if (activity == null || activity.isFinishing || activity.isDestroyed || projector == null) return
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 18), dp(activity, 10), dp(activity, 18), dp(activity, 8))
        }
        val scroll = ScrollView(activity)
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list, LinearLayout.LayoutParams(-1, -2))

        var dialog: AlertDialog? = null
        if (models.isEmpty()) {
            list.addView(
                label(activity, activity.getString(R.string.projector_assign_no_models), 14f, StillwaterUi.SOFT, false),
            )
        } else {
            for (model in models) {
                val compatible = GgufSelection.isCompatible(
                    model.familyId,
                    model.embeddingDim,
                    projector.familyId,
                    projector.embeddingDim,
                )
                val text = if (compatible) {
                    "${model.displayName} (${activity.getString(R.string.projector_picker_compatible)})"
                } else {
                    model.displayName
                }
                val btn = actionButton(activity, text, compatible).apply {
                    setOnClickListener {
                        dialog?.dismiss()
                        onSelectModel.accept(model.id)
                    }
                }
                addSpacerRow(activity, list, btn)
            }
        }
        content.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        val builder = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.projector_assign_title, projector.displayName))
            .setView(content)
            .setNegativeButton(R.string.cancel, null)
        dialog = StillwaterUi.showDialog(builder)
    }

    @JvmStatic
    fun confirmRemoveModel(
        activity: Activity?,
        model: ModelLibraryStore.SavedModel?,
        onConfirm: Runnable,
    ) {
        if (activity == null || activity.isFinishing || activity.isDestroyed || model == null) return
        val size = ModelLibraryStore.formatSize(model.sizeBytes)
        val body = when {
            model.source == ModelLibraryStore.Source.EXTERNAL_URI ->
                activity.getString(R.string.remove_model_body_link, model.displayName)
            size.isNotEmpty() ->
                activity.getString(R.string.remove_model_body_copy, model.displayName, size)
            else ->
                activity.getString(R.string.remove_model_body_copy_unknown, model.displayName)
        }
        StillwaterUi.showDialog(
            AlertDialog.Builder(activity)
                .setTitle(R.string.remove_model_title)
                .setMessage(body)
                .setPositiveButton(R.string.model_action_remove) { _, _ -> onConfirm.run() }
                .setNegativeButton(R.string.cancel, null),
        )
    }

    @JvmStatic
    fun confirmRemoveProjector(
        activity: Activity?,
        projector: ModelLibraryStore.SavedProjector?,
        onConfirm: Runnable,
    ) {
        if (activity == null || activity.isFinishing || activity.isDestroyed || projector == null) return
        val size = ModelLibraryStore.formatSize(projector.sizeBytes)
        val body = when {
            projector.source == ModelLibraryStore.Source.EXTERNAL_URI ->
                activity.getString(R.string.remove_projector_body_link, projector.displayName)
            size.isNotEmpty() ->
                activity.getString(R.string.remove_projector_body_copy, projector.displayName, size)
            else ->
                activity.getString(R.string.remove_projector_body_copy_unknown, projector.displayName)
        }
        StillwaterUi.showDialog(
            AlertDialog.Builder(activity)
                .setTitle(R.string.remove_projector_title)
                .setMessage(body)
                .setPositiveButton(R.string.model_action_remove) { _, _ -> onConfirm.run() }
                .setNegativeButton(R.string.cancel, null),
        )
    }

    private fun modalityLabel(activity: Activity, modality: ModelLibraryStore.Modality): String =
        when (modality) {
            ModelLibraryStore.Modality.OMNI -> activity.getString(R.string.model_modality_omni)
            ModelLibraryStore.Modality.VISION -> activity.getString(R.string.model_modality_vision)
            ModelLibraryStore.Modality.AUDIO -> activity.getString(R.string.model_modality_audio)
            ModelLibraryStore.Modality.TEXT -> activity.getString(R.string.model_modality_text)
        }

    private fun addSpacerRow(activity: Activity, parent: LinearLayout, button: Button) {
        StillwaterReadable.addFlexibleFullWidth(parent, button, 44)
        val lp = button.layoutParams as? LinearLayout.LayoutParams ?: return
        lp.bottomMargin = dp(activity, 8)
        button.layoutParams = lp
    }

    private fun actionButton(activity: Activity, text: String, accent: Boolean): Button =
        Button(activity).apply {
            this.text = text
            isAllCaps = false
            if (accent) StillwaterUi.accentOutlined(this) else StillwaterUi.outlined(this)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10))
            StillwaterReadable.prepareWrappingControl(this, InterfaceSize.minTouchPx(activity))
        }

    private fun label(
        activity: Activity,
        text: String,
        sp: Float,
        color: Int,
        medium: Boolean,
    ): TextView = TextView(activity).apply {
        this.text = text
        StillwaterReadable.setTextSizeSp(this, sp)
        setTextColor(color)
        typeface = if (medium) StillwaterUi.sansMedium(activity) else StillwaterUi.sans(activity)
        StillwaterReadable.prepareWrappingLabel(this)
    }

    private fun cardBox(activity: Activity, highlighted: Boolean): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(activity, 12)
            setPadding(pad, pad, pad, pad)
            val bg = GradientDrawable().apply {
                cornerRadius = dp(activity, 12).toFloat()
                setColor(StillwaterUi.RAISED)
                setStroke(
                    maxOf(1, dp(activity, 1)),
                    if (highlighted) StillwaterUi.CANDLE else StillwaterUi.BORDER_SUBTLE,
                )
            }
            background = bg
        }

    private fun dp(activity: Activity, n: Int): Int =
        Math.round(n * activity.resources.displayMetrics.density)
}
