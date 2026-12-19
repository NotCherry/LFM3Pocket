package com.notcherry.lfm3pocket

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * Organizes Hanami Settings into approachable `Normal` (everyday essentials) and
 * `Advanced` (inference tuning, background runtime, MCP, diagnostics) modes so newcomers
 * are not greeted by a 15-card wall of power-user controls.
 *
 * Members stay public inside this internal class (repo conversion pattern): marking them
 * internal would name-mangle them and break the Java caller in MainActivity.
 */
@Suppress("TooManyFunctions")
internal class SettingsModeController(private val ui: SettingsUiFactory) {
    private var normalButton: Button? = null
    private var advancedButton: Button? = null
    private var normalContainerView: LinearLayout? = null
    private var advancedContainerView: LinearLayout? = null
    private var saveInferenceView: View? = null
    private var saveSearchView: View? = null
    private var scrollHost: ScrollView? = null
    private var switcherTrack: LinearLayout? = null
    private var searchActive: Boolean = false
    private var advancedMode: Boolean = readSavedMode(ui.settingsActivity())

    /**
     * Mounts the Settings title + Back header above the scrollable configuration area.
     * Stacks vertically at large fontScale / narrow widths so the serif title gets full width
     * instead of wrapping one character per line and crushing the ScrollView viewport.
     */
    fun mountHeader(settingsRoot: LinearLayout, ink: Int, onBack: Runnable) {
        val stacked = StillwaterReadable.shouldStack(ui.settingsActivity())
        val settingsHeader = LinearLayout(ui.settingsActivity())
        settingsHeader.orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        settingsHeader.gravity = if (stacked) Gravity.START else Gravity.CENTER_VERTICAL
        settingsHeader.setPadding(0, ui.dp(4), 0, ui.dp(if (stacked) 8 else 10))

        val settingsHeading = ui.label(ui.getString(R.string.settings_title), 26, ink)
        settingsHeading.typeface = StillwaterUi.serif(ui.settingsActivity())
        StillwaterReadable.prepareWrappingLabel(settingsHeading)
        if (stacked) {
            settingsHeader.addView(
                settingsHeading,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        } else {
            settingsHeader.addView(
                settingsHeading,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ),
            )
        }

        val settingsBack = ui.button(ui.getString(R.string.back_to_chat))
        settingsBack.id = R.id.settings_back
        StillwaterUi.outlined(settingsBack)
        StillwaterReadable.setTextSizeSp(settingsBack, 14f)
        settingsBack.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8))
        val backFloor = maxOf(ui.dp(48), InterfaceSize.minTouchPx(ui.settingsActivity()))
        settingsBack.minimumHeight = backFloor
        settingsBack.minWidth = backFloor
        settingsBack.setOnClickListener { onBack.run() }
        StillwaterReadable.prepareWrappingControl(settingsBack, backFloor)
        val backParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        if (stacked) {
            backParams.topMargin = ui.dp(6)
        }
        settingsHeader.addView(settingsBack, backParams)

        settingsRoot.addView(
            settingsHeader,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        val settingsHeaderDivider = View(ui.settingsActivity())
        settingsHeaderDivider.setBackgroundColor(StillwaterUi.BORDER_SUBTLE)
        settingsRoot.addView(
            settingsHeaderDivider,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                maxOf(1, ui.dp(1)),
            ),
        )
    }

    /** Mounts the rounded [Normal | Advanced] segmented switcher at the top of Settings content. */
    fun mountSwitcher(parent: LinearLayout) {
        val track = LinearLayout(ui.settingsActivity())
        switcherTrack = track
        track.orientation = LinearLayout.VERTICAL
        StillwaterUi.segmentedTrack(track)

        val normal = ui.button(ui.getString(R.string.settings_mode_normal))
        normalButton = normal
        normal.id = R.id.settings_mode_normal
        normal.setOnClickListener { setAdvancedMode(false, true) }

        val advanced = ui.button(ui.getString(R.string.settings_mode_advanced))
        advancedButton = advanced
        advanced.id = R.id.settings_mode_advanced
        advanced.setOnClickListener { setAdvancedMode(true, true) }

        val row = StillwaterReadable.addFlexibleButtonRow(
            track,
            ui.settingsActivity(),
            44,
            floatArrayOf(1f, 1f),
            normal,
            advanced,
        )
        val rowLp = row.layoutParams as LinearLayout.LayoutParams
        rowLp.topMargin = 0
        row.layoutParams = rowLp

        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        params.topMargin = ui.dp(2)
        params.bottomMargin = ui.dp(12)
        parent.addView(track, params)
    }

    /** Creates the two logical Settings groups inside the main scroll configuration layout. */
    fun mountGroups(configuration: LinearLayout) {
        val normal = LinearLayout(ui.settingsActivity())
        normalContainerView = normal
        normal.id = R.id.settings_normal_group
        normal.orientation = LinearLayout.VERTICAL
        val normalHint = ui.label(ui.getString(R.string.settings_mode_normal_hint), 13, StillwaterUi.MUTED)
        normalHint.setPadding(ui.dp(2), 0, ui.dp(2), ui.dp(12))
        StillwaterReadable.prepareWrappingLabel(normalHint)
        normal.addView(normalHint)
        configuration.addView(
            normal,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        val advanced = LinearLayout(ui.settingsActivity())
        advancedContainerView = advanced
        advanced.id = R.id.settings_advanced_group
        advanced.orientation = LinearLayout.VERTICAL
        val advancedHint =
            ui.label(ui.getString(R.string.settings_mode_advanced_hint), 13, StillwaterUi.MUTED)
        advancedHint.setPadding(ui.dp(2), 0, ui.dp(2), ui.dp(12))
        StillwaterReadable.prepareWrappingLabel(advancedHint)
        advanced.addView(advancedHint)
        configuration.addView(
            advanced,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    /** Appends a subtle footer CTA in Normal mode so newcomers can easily discover Advanced controls. */
    fun mountNormalFooterCta() {
        val container = normalContainerView ?: return
        val openAdvanced = ui.button(ui.getString(R.string.settings_switch_to_advanced))
        StillwaterUi.outlined(openAdvanced)
        openAdvanced.setOnClickListener { setAdvancedMode(true, true) }
        StillwaterReadable.addFlexibleFullWidth(container, openAdvanced, 48)
    }

    fun bindScrollAndFooter(scroll: ScrollView, saveInference: View, saveSearch: View) {
        scrollHost = scroll
        saveInferenceView = saveInference
        saveSearchView = saveSearch
        applyState(false)
    }

    fun normalContainer(): LinearLayout? = normalContainerView

    fun advancedContainer(): LinearLayout? = advancedContainerView

    fun isAdvancedMode(): Boolean = advancedMode

    fun setAdvancedMode(advanced: Boolean, persist: Boolean) {
        val changed = advancedMode != advanced
        advancedMode = advanced
        if (persist) {
            saveMode(ui.settingsActivity(), advanced)
        }
        applyState(changed)
    }

    /**
     * While a settings search query is active both groups show (filtered by
     * [SettingsSearchController]) and the mode switcher hides; clearing the
     * query restores the persisted Normal/Advanced mode exactly.
     */
    fun setSearchActive(active: Boolean) {
        searchActive = active
        applyState(false)
    }

    private fun applyState(resetScroll: Boolean) {
        StillwaterUi.segmented(normalButton, !advancedMode)
        StillwaterUi.segmented(advancedButton, advancedMode)
        switcherTrack?.visibility = if (searchActive) View.GONE else View.VISIBLE
        normalContainerView?.visibility =
            if (searchActive || !advancedMode) View.VISIBLE else View.GONE
        advancedContainerView?.visibility =
            if (searchActive || advancedMode) View.VISIBLE else View.GONE
        saveInferenceView?.visibility = if (advancedMode) View.VISIBLE else View.GONE
        saveSearchView?.visibility = if (advancedMode) View.GONE else View.VISIBLE
        if (resetScroll) {
            scrollHost?.scrollTo(0, 0)
        }
    }

    companion object {
        const val PREF_ADVANCED_MODE = "settings_mode_advanced"

        @JvmStatic
        fun readSavedMode(context: Context?): Boolean {
            if (context == null) return false
            val prefs = context.getSharedPreferences(RuntimePreferences.FILE, Context.MODE_PRIVATE)
            return prefs.getBoolean(PREF_ADVANCED_MODE, false)
        }

        @JvmStatic
        fun saveMode(context: Context?, advanced: Boolean) {
            if (context == null) return
            context.getSharedPreferences(RuntimePreferences.FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(PREF_ADVANCED_MODE, advanced)
                .apply()
        }
    }
}
