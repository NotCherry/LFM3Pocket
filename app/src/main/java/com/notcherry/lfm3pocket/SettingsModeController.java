package com.notcherry.lfm3pocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Organizes Hanami Settings into approachable {@code Normal} (everyday essentials) and
 * {@code Advanced} (inference tuning, background runtime, MCP, diagnostics) modes so newcomers
 * are not greeted by a 15-card wall of power-user controls.
 */
final class SettingsModeController {
    static final String PREF_ADVANCED_MODE = "settings_mode_advanced";

    private final SettingsUiFactory ui;
    private Button normalButton;
    private Button advancedButton;
    private LinearLayout normalContainer;
    private LinearLayout advancedContainer;
    private View saveInferenceView;
    private View saveSearchView;
    private ScrollView scrollHost;
    private boolean advancedMode;

    SettingsModeController(SettingsUiFactory ui) {
        this.ui = ui;
        this.advancedMode = readSavedMode(ui.settingsActivity());
    }

    static boolean readSavedMode(Context context) {
        if (context == null) return false;
        SharedPreferences prefs = context.getSharedPreferences(RuntimePreferences.FILE, Context.MODE_PRIVATE);
        return prefs.getBoolean(PREF_ADVANCED_MODE, false);
    }

    static void saveMode(Context context, boolean advanced) {
        if (context == null) return;
        context.getSharedPreferences(RuntimePreferences.FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(PREF_ADVANCED_MODE, advanced)
                .apply();
    }

    /**
     * Mounts the Settings title + Back header above the scrollable configuration area.
     * Stacks vertically at large fontScale / narrow widths so the serif title gets full width
     * instead of wrapping one character per line and crushing the ScrollView viewport.
     */
    void mountHeader(LinearLayout settingsRoot, int ink, Runnable onBack) {
        boolean stacked = StillwaterReadable.shouldStack(ui.settingsActivity());
        LinearLayout settingsHeader = new LinearLayout(ui.settingsActivity());
        settingsHeader.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        settingsHeader.setGravity(stacked ? Gravity.START : Gravity.CENTER_VERTICAL);
        settingsHeader.setPadding(0, ui.dp(4), 0, ui.dp(stacked ? 8 : 10));

        TextView settingsHeading = ui.label(ui.getString(R.string.settings_title), 26, ink);
        settingsHeading.setTypeface(StillwaterUi.serif(ui.settingsActivity()));
        StillwaterReadable.prepareWrappingLabel(settingsHeading);
        if (stacked) {
            settingsHeader.addView(settingsHeading, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        } else {
            settingsHeader.addView(settingsHeading, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }

        Button settingsBack = ui.button(ui.getString(R.string.back_to_chat));
        settingsBack.setId(R.id.settings_back);
        StillwaterUi.accentOutlined(settingsBack);
        StillwaterReadable.setTextSizeSp(settingsBack, 14f);
        settingsBack.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8));
        int backFloor = Math.max(ui.dp(48), InterfaceSize.minTouchPx(ui.settingsActivity()));
        settingsBack.setMinimumHeight(backFloor);
        settingsBack.setMinWidth(backFloor);
        settingsBack.setOnClickListener(v -> onBack.run());
        StillwaterReadable.prepareWrappingControl(settingsBack, backFloor);
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        if (stacked) {
            backParams.topMargin = ui.dp(6);
        }
        settingsHeader.addView(settingsBack, backParams);

        settingsRoot.addView(settingsHeader, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        View settingsHeaderDivider = new View(ui.settingsActivity());
        settingsHeaderDivider.setBackgroundColor(StillwaterUi.BORDER_SUBTLE);
        settingsRoot.addView(settingsHeaderDivider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1))));
    }

    /** Mounts the rounded [Normal | Advanced] segmented switcher at the top of Settings content. */
    void mountSwitcher(LinearLayout parent) {
        LinearLayout track = new LinearLayout(ui.settingsActivity());
        track.setOrientation(LinearLayout.VERTICAL);
        StillwaterUi.segmentedTrack(track);

        normalButton = ui.button(ui.getString(R.string.settings_mode_normal));
        normalButton.setId(R.id.settings_mode_normal);
        normalButton.setOnClickListener(v -> setAdvancedMode(false, true));

        advancedButton = ui.button(ui.getString(R.string.settings_mode_advanced));
        advancedButton.setId(R.id.settings_mode_advanced);
        advancedButton.setOnClickListener(v -> setAdvancedMode(true, true));

        LinearLayout row = StillwaterReadable.addFlexibleButtonRow(track, ui.settingsActivity(), 44,
                new float[]{1f, 1f}, normalButton, advancedButton);
        LinearLayout.LayoutParams rowLp = (LinearLayout.LayoutParams) row.getLayoutParams();
        rowLp.topMargin = 0;
        row.setLayoutParams(rowLp);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = ui.dp(2);
        params.bottomMargin = ui.dp(12);
        parent.addView(track, params);
    }

    /** Creates the two logical Settings groups inside the main scroll configuration layout. */
    void mountGroups(LinearLayout configuration) {
        normalContainer = new LinearLayout(ui.settingsActivity());
        normalContainer.setId(R.id.settings_normal_group);
        normalContainer.setOrientation(LinearLayout.VERTICAL);
        TextView normalHint = ui.label(ui.getString(R.string.settings_mode_normal_hint), 13, StillwaterUi.MUTED);
        normalHint.setPadding(ui.dp(2), 0, ui.dp(2), ui.dp(12));
        StillwaterReadable.prepareWrappingLabel(normalHint);
        normalContainer.addView(normalHint);
        configuration.addView(normalContainer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        advancedContainer = new LinearLayout(ui.settingsActivity());
        advancedContainer.setId(R.id.settings_advanced_group);
        advancedContainer.setOrientation(LinearLayout.VERTICAL);
        TextView advancedHint = ui.label(ui.getString(R.string.settings_mode_advanced_hint), 13, StillwaterUi.MUTED);
        advancedHint.setPadding(ui.dp(2), 0, ui.dp(2), ui.dp(12));
        StillwaterReadable.prepareWrappingLabel(advancedHint);
        advancedContainer.addView(advancedHint);
        configuration.addView(advancedContainer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    /** Appends a subtle footer CTA in Normal mode so newcomers can easily discover Advanced controls. */
    void mountNormalFooterCta() {
        if (normalContainer == null) return;
        Button openAdvanced = ui.button(ui.getString(R.string.settings_switch_to_advanced));
        StillwaterUi.outlined(openAdvanced);
        openAdvanced.setOnClickListener(v -> setAdvancedMode(true, true));
        StillwaterReadable.addFlexibleFullWidth(normalContainer, openAdvanced, 48);
    }

    void bindScrollAndFooter(ScrollView scroll, View saveInference, View saveSearch) {
        this.scrollHost = scroll;
        this.saveInferenceView = saveInference;
        this.saveSearchView = saveSearch;
        applyState(false);
    }

    LinearLayout normalContainer() {
        return normalContainer;
    }

    LinearLayout advancedContainer() {
        return advancedContainer;
    }

    boolean isAdvancedMode() {
        return advancedMode;
    }

    void setAdvancedMode(boolean advanced, boolean persist) {
        boolean changed = this.advancedMode != advanced;
        this.advancedMode = advanced;
        if (persist) {
            saveMode(ui.settingsActivity(), advanced);
        }
        applyState(changed);
    }

    private void applyState(boolean resetScroll) {
        StillwaterUi.segmented(normalButton, !advancedMode);
        StillwaterUi.segmented(advancedButton, advancedMode);
        if (normalContainer != null) {
            normalContainer.setVisibility(advancedMode ? View.GONE : View.VISIBLE);
        }
        if (advancedContainer != null) {
            advancedContainer.setVisibility(advancedMode ? View.VISIBLE : View.GONE);
        }
        if (saveInferenceView != null) {
            saveInferenceView.setVisibility(advancedMode ? View.VISIBLE : View.GONE);
        }
        if (saveSearchView != null) {
            saveSearchView.setVisibility(advancedMode ? View.GONE : View.VISIBLE);
        }
        if (resetScroll && scrollHost != null) {
            scrollHost.scrollTo(0, 0);
        }
    }
}
