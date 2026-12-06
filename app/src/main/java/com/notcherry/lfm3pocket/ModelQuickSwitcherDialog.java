package com.notcherry.lfm3pocket;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.function.Consumer;

/**
 * Reusable Stillwater dialogs for switching saved models, pairing/detaching projectors,
 * and confirming library entry removal without bloating {@link MainActivity}.
 */
final class ModelQuickSwitcherDialog {
    interface SwitcherCallbacks {
        void onLoadModel(String modelId);
        void onSetDefaultModel(String modelId);
        void onManageModels();
    }

    interface ProjectorLaunchHook {
        void launch(boolean externalUri, String targetModelId);
    }

    static ModelManagerPanel.LibraryCallbacks createHubCallbacks(
            Activity activity,
            ModelImportCoordinator coordinator,
            ProjectorLaunchHook launchProjectorPicker) {
        return new ModelManagerPanel.LibraryCallbacks() {
            @Override public void onLoadSavedModel(String modelId) {
                coordinator.loadSavedModel(modelId);
            }
            @Override public void onSetDefaultModel(String modelId) {
                coordinator.setStartupDefaultModel(modelId);
            }
            @Override public void onSetStartupDefaultMode(ModelLibraryStore.StartupDefaultMode mode) {
                coordinator.setStartupDefaultMode(mode);
            }
            @Override public void onOpenProjectorPicker(String modelId) {
                ModelLibraryStore.Snapshot snap = coordinator.reconciledSnapshot();
                ModelLibraryStore.SavedModel model = snap.findModelById(modelId);
                if (model == null) return;
                showProjectorPicker(activity, model, snap.compatibleProjectorsFor(model),
                        snap.incompatibleProjectorsFor(model), snap.resolveEffectiveProjector(model),
                        new ProjectorPickerCallbacks() {
                            @Override public void onSelectAuto(String id) {
                                coordinator.setModelProjector(id, ModelLibraryStore.ProjectorPreference.AUTO, "");
                            }
                            @Override public void onSelectProjector(String id, String projId) {
                                coordinator.setModelProjector(id, ModelLibraryStore.ProjectorPreference.EXPLICIT, projId);
                            }
                            @Override public void onSelectTextOnly(String id) {
                                coordinator.setModelProjector(id, ModelLibraryStore.ProjectorPreference.TEXT_ONLY, "");
                            }
                            @Override public void onLinkNewProjector(String id) {
                                launchProjectorPicker.launch(true, id);
                            }
                            @Override public void onImportNewProjector(String id) {
                                launchProjectorPicker.launch(false, id);
                            }
                        });
            }
            @Override public void onDetachProjector(String modelId) {
                coordinator.setModelProjector(modelId, ModelLibraryStore.ProjectorPreference.TEXT_ONLY, "");
            }
            @Override public void onRemoveSavedModel(String modelId) {
                ModelLibraryStore.SavedModel model = coordinator.reconciledSnapshot().findModelById(modelId);
                confirmRemoveModel(activity, model, () -> coordinator.removeSavedModel(modelId));
            }
            @Override public void onAssignProjector(String projectorId) {
                ModelLibraryStore.Snapshot snap = coordinator.reconciledSnapshot();
                ModelLibraryStore.SavedProjector proj = snap.findProjectorById(projectorId);
                showAssignProjectorToModel(activity, proj, snap.models, targetModelId ->
                        coordinator.setModelProjector(targetModelId,
                                ModelLibraryStore.ProjectorPreference.EXPLICIT, projectorId));
            }
            @Override public void onRemoveSavedProjector(String projectorId) {
                ModelLibraryStore.SavedProjector proj =
                        coordinator.reconciledSnapshot().findProjectorById(projectorId);
                confirmRemoveProjector(activity, proj, () -> coordinator.removeSavedProjector(projectorId));
            }
        };
    }

    static void showForActivity(Activity activity, ModelImportCoordinator coordinator,
                                ModelRuntime runtime, boolean busy, Runnable onManageModels) {
        ModelLibraryStore.Snapshot snap = coordinator.reconciledSnapshot();
        String activeKey = runtime == null ? "" : runtime.loadedModelKey();
        showModelSwitcher(activity, snap, activeKey, busy, new SwitcherCallbacks() {
            @Override public void onLoadModel(String modelId) {
                coordinator.loadSavedModel(modelId);
            }
            @Override public void onSetDefaultModel(String modelId) {
                coordinator.setStartupDefaultModel(modelId);
            }
            @Override public void onManageModels() {
                onManageModels.run();
            }
        });
    }

    interface ProjectorPickerCallbacks {
        void onSelectAuto(String modelId);
        void onSelectProjector(String modelId, String projectorId);
        void onSelectTextOnly(String modelId);
        void onLinkNewProjector(String modelId);
        void onImportNewProjector(String modelId);
    }

    private ModelQuickSwitcherDialog() {}

    static void showModelSwitcher(Activity activity, ModelLibraryStore.Snapshot snapshot,
                                  String loadedModelKey, boolean busy,
                                  SwitcherCallbacks callbacks) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 18);
        content.setPadding(pad, dp(activity, 10), pad, dp(activity, 8));

        ModelLibraryStore.SavedModel defaultModel = snapshot.defaultModel();
        String defaultSummary;
        if (defaultModel == null) {
            defaultSummary = activity.getString(R.string.startup_default_none);
        } else {
            ModelLibraryStore.SavedProjector defProj = snapshot.resolveEffectiveProjector(defaultModel);
            defaultSummary = defProj == null
                    ? defaultModel.displayName
                    : activity.getString(R.string.startup_default_with_projector,
                            defaultModel.displayName, defProj.displayName);
        }
        TextView defaultBanner = label(activity,
                activity.getString(R.string.startup_default_summary, defaultSummary),
                13f, StillwaterUi.CANDLE, true);
        content.addView(defaultBanner);

        TextView modeHint = label(activity,
                activity.getString(snapshot.startupDefaultMode == ModelLibraryStore.StartupDefaultMode.LAST_LOADED
                        ? R.string.startup_mode_last_loaded
                        : R.string.startup_mode_pinned),
                12f, StillwaterUi.MUTED, false);
        modeHint.setPadding(0, dp(activity, 2), 0, dp(activity, 12));
        content.addView(modeHint);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new LinearLayout.LayoutParams(-1, -2));

        final AlertDialog[] holder = new AlertDialog[1];
        if (snapshot.models.isEmpty()) {
            TextView empty = label(activity, activity.getString(R.string.model_switcher_empty),
                    14f, StillwaterUi.SOFT, false);
            empty.setPadding(0, dp(activity, 6), 0, dp(activity, 6));
            list.addView(empty);
        } else {
            for (ModelLibraryStore.SavedModel model : snapshot.models) {
                boolean isLoaded = loadedModelKey != null && !loadedModelKey.isEmpty()
                        && model.pathOrUri.equals(loadedModelKey);
                boolean isDefault = model.id.equals(snapshot.defaultModelId);
                ModelLibraryStore.SavedProjector effProj = snapshot.resolveEffectiveProjector(model);
                ModelLibraryStore.Modality mod = snapshot.effectiveModalityFor(model);

                LinearLayout rowCard = cardBox(activity, isLoaded);
                LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
                cardLp.bottomMargin = dp(activity, 10);

                TextView title = label(activity, model.displayName, 15f, StillwaterUi.INK, true);
                rowCard.addView(title);

                StringBuilder meta = new StringBuilder();
                if (isLoaded) meta.append(activity.getString(R.string.model_badge_loaded));
                if (isDefault) {
                    if (meta.length() > 0) meta.append(" · ");
                    meta.append(activity.getString(R.string.model_badge_default));
                }
                if (meta.length() > 0) {
                    TextView badges = label(activity, meta.toString(), 12.5f,
                            isLoaded ? StillwaterUi.OK : StillwaterUi.CANDLE, true);
                    badges.setPadding(0, dp(activity, 2), 0, 0);
                    rowCard.addView(badges);
                }

                String projLabel = effProj == null
                        ? activity.getString(R.string.projector_none)
                        : effProj.displayName;
                String sourceLabel = activity.getString(
                        model.source == ModelLibraryStore.Source.EXTERNAL_URI
                                ? R.string.model_source_link : R.string.model_source_copy);
                String sizeLabel = ModelLibraryStore.formatSize(model.sizeBytes);
                String details = modalityLabel(activity, mod) + " · " + sourceLabel
                        + (sizeLabel.isEmpty() ? "" : " · " + sizeLabel)
                        + "\n" + activity.getString(R.string.projector_label, projLabel);
                TextView sub = label(activity, details, 13f, StillwaterUi.SOFT, false);
                sub.setPadding(0, dp(activity, 4), 0, dp(activity, 8));
                rowCard.addView(sub);

                Button loadBtn = actionButton(activity,
                        activity.getString(isLoaded ? R.string.reload_model : R.string.model_action_load),
                        true);
                loadBtn.setEnabled(!busy);
                loadBtn.setOnClickListener(v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    callbacks.onLoadModel(model.id);
                });

                if (!isDefault) {
                    Button defBtn = actionButton(activity,
                            activity.getString(R.string.model_action_set_default), false);
                    defBtn.setEnabled(!busy);
                    defBtn.setOnClickListener(v -> {
                        if (holder[0] != null) holder[0].dismiss();
                        callbacks.onSetDefaultModel(model.id);
                    });
                    StillwaterReadable.addFlexibleButtonRow(rowCard, activity, 44, loadBtn, defBtn);
                } else {
                    StillwaterReadable.addFlexibleFullWidth(rowCard, loadBtn, 44);
                }
                list.addView(rowCard, cardLp);
            }
        }

        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, -2);
        content.addView(scroll, scrollLp);

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(R.string.model_switcher_title)
                .setView(content)
                .setPositiveButton(R.string.model_switcher_manage, (d, w) -> callbacks.onManageModels())
                .setNegativeButton(R.string.cancel, null);
        holder[0] = StillwaterUi.showDialog(builder);
    }

    static void showProjectorPicker(Activity activity,
                                    ModelLibraryStore.SavedModel model,
                                    List<ModelLibraryStore.SavedProjector> compatible,
                                    List<ModelLibraryStore.SavedProjector> others,
                                    ModelLibraryStore.SavedProjector effective,
                                    ProjectorPickerCallbacks callbacks) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || model == null) return;

        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 18);
        content.setPadding(pad, dp(activity, 10), pad, dp(activity, 8));

        ScrollView scroll = new ScrollView(activity);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new LinearLayout.LayoutParams(-1, -2));

        final AlertDialog[] holder = new AlertDialog[1];

        if (!compatible.isEmpty()) {
            Button autoBtn = actionButton(activity,
                    activity.getString(R.string.projector_picker_auto, compatible.get(0).displayName),
                    model.projectorPreference == ModelLibraryStore.ProjectorPreference.AUTO);
            autoBtn.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                callbacks.onSelectAuto(model.id);
            });
            addSpacerRow(activity, list, autoBtn);
        }

        for (ModelLibraryStore.SavedProjector proj : compatible) {
            boolean selected = effective != null && proj.id.equals(effective.id)
                    && model.projectorPreference == ModelLibraryStore.ProjectorPreference.EXPLICIT;
            String title = proj.displayName + " · " + modalityLabel(activity, proj.modality)
                    + " (" + activity.getString(R.string.projector_picker_compatible) + ")";
            Button btn = actionButton(activity, title, selected);
            btn.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                callbacks.onSelectProjector(model.id, proj.id);
            });
            addSpacerRow(activity, list, btn);
        }

        for (ModelLibraryStore.SavedProjector proj : others) {
            boolean selected = effective != null && proj.id.equals(effective.id)
                    && model.projectorPreference == ModelLibraryStore.ProjectorPreference.EXPLICIT;
            String title = proj.displayName + " · " + modalityLabel(activity, proj.modality)
                    + " (" + activity.getString(R.string.projector_picker_other_family) + ")";
            Button btn = actionButton(activity, title, selected);
            btn.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                callbacks.onSelectProjector(model.id, proj.id);
            });
            addSpacerRow(activity, list, btn);
        }

        boolean textOnlySelected = model.projectorPreference == ModelLibraryStore.ProjectorPreference.TEXT_ONLY
                || (effective == null && compatible.isEmpty());
        Button noneBtn = actionButton(activity,
                activity.getString(R.string.projector_picker_none), textOnlySelected);
        noneBtn.setOnClickListener(v -> {
            if (holder[0] != null) holder[0].dismiss();
            callbacks.onSelectTextOnly(model.id);
        });
        addSpacerRow(activity, list, noneBtn);

        View divider = new View(activity);
        divider.setBackgroundColor(StillwaterUi.BORDER_SUBTLE);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(activity, 1)));
        divLp.topMargin = dp(activity, 6);
        divLp.bottomMargin = dp(activity, 10);
        list.addView(divider, divLp);

        Button linkBtn = actionButton(activity,
                activity.getString(R.string.projector_picker_link_new), false);
        linkBtn.setOnClickListener(v -> {
            if (holder[0] != null) holder[0].dismiss();
            callbacks.onLinkNewProjector(model.id);
        });
        addSpacerRow(activity, list, linkBtn);

        Button importBtn = actionButton(activity,
                activity.getString(R.string.projector_picker_import_new), false);
        importBtn.setOnClickListener(v -> {
            if (holder[0] != null) holder[0].dismiss();
            callbacks.onImportNewProjector(model.id);
        });
        addSpacerRow(activity, list, importBtn);

        content.addView(scroll, new LinearLayout.LayoutParams(-1, -2));

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.projector_picker_title, model.displayName))
                .setView(content)
                .setNegativeButton(R.string.cancel, null);
        holder[0] = StillwaterUi.showDialog(builder);
    }

    static void showAssignProjectorToModel(Activity activity,
                                           ModelLibraryStore.SavedProjector projector,
                                           List<ModelLibraryStore.SavedModel> models,
                                           Consumer<String> onSelectModel) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || projector == null) return;
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 18);
        content.setPadding(pad, dp(activity, 10), pad, dp(activity, 8));

        ScrollView scroll = new ScrollView(activity);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new LinearLayout.LayoutParams(-1, -2));

        final AlertDialog[] holder = new AlertDialog[1];
        if (models.isEmpty()) {
            list.addView(label(activity, activity.getString(R.string.projector_assign_no_models),
                    14f, StillwaterUi.SOFT, false));
        } else {
            for (ModelLibraryStore.SavedModel model : models) {
                boolean compatible = GgufSelection.isCompatible(
                        model.familyId, model.embeddingDim, projector.familyId, projector.embeddingDim);
                String text = model.displayName + (compatible
                        ? " (" + activity.getString(R.string.projector_picker_compatible) + ")"
                        : "");
                Button btn = actionButton(activity, text, compatible);
                btn.setOnClickListener(v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    onSelectModel.accept(model.id);
                });
                addSpacerRow(activity, list, btn);
            }
        }
        content.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.projector_assign_title, projector.displayName))
                .setView(content)
                .setNegativeButton(R.string.cancel, null);
        holder[0] = StillwaterUi.showDialog(builder);
    }

    static void confirmRemoveModel(Activity activity, ModelLibraryStore.SavedModel model,
                                   Runnable onConfirm) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || model == null) return;
        String size = ModelLibraryStore.formatSize(model.sizeBytes);
        String body;
        if (model.source == ModelLibraryStore.Source.EXTERNAL_URI) {
            body = activity.getString(R.string.remove_model_body_link, model.displayName);
        } else if (!size.isEmpty()) {
            body = activity.getString(R.string.remove_model_body_copy, model.displayName, size);
        } else {
            body = activity.getString(R.string.remove_model_body_copy_unknown, model.displayName);
        }
        StillwaterUi.showDialog(new AlertDialog.Builder(activity)
                .setTitle(R.string.remove_model_title)
                .setMessage(body)
                .setPositiveButton(R.string.model_action_remove, (d, w) -> onConfirm.run())
                .setNegativeButton(R.string.cancel, null));
    }

    static void confirmRemoveProjector(Activity activity, ModelLibraryStore.SavedProjector projector,
                                       Runnable onConfirm) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || projector == null) return;
        String size = ModelLibraryStore.formatSize(projector.sizeBytes);
        String body;
        if (projector.source == ModelLibraryStore.Source.EXTERNAL_URI) {
            body = activity.getString(R.string.remove_projector_body_link, projector.displayName);
        } else if (!size.isEmpty()) {
            body = activity.getString(R.string.remove_projector_body_copy, projector.displayName, size);
        } else {
            body = activity.getString(R.string.remove_projector_body_copy_unknown, projector.displayName);
        }
        StillwaterUi.showDialog(new AlertDialog.Builder(activity)
                .setTitle(R.string.remove_projector_title)
                .setMessage(body)
                .setPositiveButton(R.string.model_action_remove, (d, w) -> onConfirm.run())
                .setNegativeButton(R.string.cancel, null));
    }

    static String modalityLabel(Activity activity, ModelLibraryStore.Modality modality) {
        if (modality == ModelLibraryStore.Modality.OMNI) {
            return activity.getString(R.string.model_modality_omni);
        }
        if (modality == ModelLibraryStore.Modality.VISION) {
            return activity.getString(R.string.model_modality_vision);
        }
        if (modality == ModelLibraryStore.Modality.AUDIO) {
            return activity.getString(R.string.model_modality_audio);
        }
        return activity.getString(R.string.model_modality_text);
    }

    private static void addSpacerRow(Activity activity, LinearLayout parent, Button button) {
        StillwaterReadable.addFlexibleFullWidth(parent, button, 44);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) button.getLayoutParams();
        if (lp != null) {
            lp.bottomMargin = dp(activity, 8);
            button.setLayoutParams(lp);
        }
    }

    private static Button actionButton(Activity activity, String text, boolean accent) {
        Button button = new Button(activity);
        button.setText(text);
        button.setAllCaps(false);
        if (accent) {
            StillwaterUi.accentOutlined(button);
        } else {
            StillwaterUi.outlined(button);
        }
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
        StillwaterReadable.prepareWrappingControl(button, InterfaceSize.minTouchPx(activity));
        return button;
    }

    private static TextView label(Activity activity, String text, float sp, int color, boolean medium) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        StillwaterReadable.setTextSizeSp(tv, sp);
        tv.setTextColor(color);
        tv.setTypeface(medium ? StillwaterUi.sansMedium(activity) : StillwaterUi.sans(activity));
        StillwaterReadable.prepareWrappingLabel(tv);
        return tv;
    }

    private static LinearLayout cardBox(Activity activity, boolean highlighted) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 12);
        box.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(activity, 12));
        bg.setColor(StillwaterUi.RAISED);
        bg.setStroke(Math.max(1, dp(activity, 1)),
                highlighted ? StillwaterUi.CANDLE : StillwaterUi.BORDER_SUBTLE);
        box.setBackground(bg);
        return box;
    }

    private static int dp(Activity activity, int n) {
        return Math.round(n * activity.getResources().getDisplayMetrics().density);
    }
}
