package com.notcherry.lfm3pocket

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import java.text.Normalizer
import java.util.Locale

/**
 * Settings as screens (docs/design-standards.md, 2026-12-19 audit).
 *
 * The list screen is search plus typographic rows (title + current human
 * value + chevron) grouped under quiet Podstawowe / Zaawansowane headings;
 * tapping a row opens that section as its own screen with a back row to the
 * list. There is no Normal/Advanced mode switcher (its gold fill broke
 * the one-gold-action rule), no "Back to chat" (the constant bottom
 * navigation owns that), and no wall of expanded sections under the rows.
 * Search filters the rows by the text inside each section
 * (diacritic-insensitive, so "jezyk" finds "JĘZYK"); clearing the query
 * restores the full list. Instant save stays inside the sections.
 *
 * Members stay public inside this internal class (repo conversion pattern):
 * marking them internal would name-mangle them and break the Java caller in
 * MainActivity.
 */
@Suppress("TooManyFunctions")
internal class SettingsNavigationController(private val ui: SettingsUiFactory) {
    private class Section(
        val view: View,
        val heading: String,
        val advanced: Boolean,
    ) {
        var row: View? = null
        var divider: View? = null
    }

    private val sections = mutableListOf<Section>()
    private val valueViews = mutableListOf<Pair<TextView, () -> String>>()
    private var titleView: TextView? = null
    private var backButton: Button? = null
    private var searchContainer: LinearLayout? = null
    private var noResults: TextView? = null
    private var normalGroup: LinearLayout? = null
    private var advancedGroup: LinearLayout? = null
    private var normalHeading: TextView? = null
    private var advancedHeading: TextView? = null
    private var normalIndex: LinearLayout? = null
    private var advancedIndex: LinearLayout? = null
    private var scrollHost: ScrollView? = null
    private var openSection: Section? = null
    private var query: String = ""
    private var listScrollY: Int = 0
    private var backCallback: OnBackPressedCallback? = null
    private var settingsVisible: Boolean = false

    /**
     * Mounts the Settings header above the scrollable area: the serif title
     * on the list screen; on a section screen a quiet back row to the list
     * plus the section title. Leaving Settings entirely is the bottom
     * navigation's job, so there is no back-to-chat control here.
     */
    fun mountHeader(settingsRoot: LinearLayout, ink: Int) {
        val header = LinearLayout(ui.settingsActivity())
        header.orientation = LinearLayout.VERTICAL
        header.setPadding(0, ui.dp(4), 0, ui.dp(10))

        val back = ui.button("‹ " + ui.getString(R.string.settings_title))
        backButton = back
        back.id = R.id.settings_back
        back.visibility = View.GONE
        StillwaterUi.quiet(back)
        StillwaterReadable.setTextSizeSp(back, 15f)
        back.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        back.setPadding(0, ui.dp(8), ui.dp(14), ui.dp(8))
        val backFloor = maxOf(ui.dp(48), InterfaceSize.minTouchPx(ui.settingsActivity()))
        back.minimumHeight = backFloor
        back.minWidth = backFloor
        back.setOnClickListener { showList() }
        StillwaterReadable.prepareWrappingControl(back, backFloor)
        header.addView(
            back,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        val title = ui.label(ui.getString(R.string.settings_title), 26, ink)
        titleView = title
        title.typeface = StillwaterUi.serif(ui.settingsActivity())
        StillwaterReadable.prepareWrappingLabel(title)
        header.addView(
            title,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        settingsRoot.addView(
            header,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        val divider = View(ui.settingsActivity())
        divider.setBackgroundColor(StillwaterUi.BORDER_SUBTLE)
        settingsRoot.addView(
            divider,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                maxOf(1, ui.dp(1)),
            ),
        )
    }

    /**
     * Creates the two list groups inside the scroll configuration layout.
     * The group names survive as quiet typographic headings — structure
     * instead of a gold mode switcher. Section cards mount into the
     * groups and stay hidden until their row opens them as a screen.
     */
    fun mountGroups(configuration: LinearLayout) {
        val normal = mountGroup(
            configuration,
            R.id.settings_normal_group,
            R.id.settings_group_normal,
            R.string.settings_group_normal,
            topPaddingDp = 8,
        )
        normalGroup = normal.first
        normalHeading = normal.second
        val advanced = mountGroup(
            configuration,
            R.id.settings_advanced_group,
            R.id.settings_group_advanced,
            R.string.settings_group_advanced,
            topPaddingDp = 24,
        )
        advancedGroup = advanced.first
        advancedHeading = advanced.second
    }

    private fun mountGroup(
        configuration: LinearLayout,
        groupId: Int,
        headingId: Int,
        headingRes: Int,
        topPaddingDp: Int,
    ): Pair<LinearLayout, TextView> {
        val group = LinearLayout(ui.settingsActivity())
        group.id = groupId
        group.orientation = LinearLayout.VERTICAL
        val heading = ui.label(
            ui.getString(headingRes).uppercase(Locale.getDefault()),
            12,
            StillwaterUi.MUTED,
        )
        heading.id = headingId
        heading.typeface = StillwaterUi.sansMedium(ui.settingsActivity())
        heading.letterSpacing = 0.12f
        heading.setPadding(0, ui.dp(topPaddingDp), 0, ui.dp(4))
        StillwaterReadable.prepareWrappingLabel(heading)
        group.addView(heading)
        configuration.addView(
            group,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        return group to heading
    }

    fun normalContainer(): LinearLayout? = normalGroup

    fun advancedContainer(): LinearLayout? = advancedGroup

    /**
     * Collects the mounted section cards, builds the row list under each
     * group heading, and mounts search above the scroll. Call after every
     * section has mounted into its group.
     */
    fun mountSearchAndIndex(
        settingsRoot: LinearLayout,
        scroll: ScrollView,
        valuesByHeading: Map<String, () -> String>,
    ) {
        scrollHost = scroll
        collectSections(normalGroup, advanced = false)
        collectSections(advancedGroup, advanced = true)
        normalIndex = mountIndex(normalGroup, advanced = false, valuesByHeading)
        advancedIndex = mountIndex(advancedGroup, advanced = true, valuesByHeading)

        val container = LinearLayout(ui.settingsActivity())
        container.orientation = LinearLayout.VERTICAL
        // The content column already carries the single 16dp margin
        // (#560); adding horizontal padding here would double it.
        container.setPadding(0, ui.dp(8), 0, ui.dp(4))
        searchContainer = container
        val field = EditText(ui.settingsActivity())
        field.id = R.id.settings_search_input
        field.isSingleLine = true
        field.inputType = InputType.TYPE_CLASS_TEXT
        field.setHint(R.string.settings_search_hint)
        StillwaterReadable.setTextSizeSp(field, 15f)
        field.typeface = StillwaterUi.sans(ui.settingsActivity())
        StillwaterUi.styleBoxedInput(field)
        field.minimumHeight = maxOf(ui.dp(48), InterfaceSize.minTouchPx(ui.settingsActivity()))
        field.setHintTextColor(StillwaterUi.DISABLED)
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                query = normalize(s?.toString().orEmpty())
                applyState()
            }
        })
        container.addView(field, LinearLayout.LayoutParams(-1, -2))
        val empty = ui.label(ui.getString(R.string.settings_search_no_results), 14, StillwaterUi.MUTED)
        empty.id = R.id.settings_search_no_results
        empty.visibility = View.GONE
        empty.setPadding(0, ui.dp(8), 0, ui.dp(4))
        StillwaterReadable.prepareWrappingLabel(empty)
        noResults = empty
        container.addView(empty)
        settingsRoot.addView(container, LinearLayout.LayoutParams(-1, -2))
        registerBackCallback()
        refreshValues()
        applyState()
    }

    /** Opens one section screen by its heading (Home Reflex card, shortcuts). */
    fun showSection(heading: String): Boolean {
        val section = sections.firstOrNull { normalize(it.heading) == normalize(heading) }
            ?: return false
        open(section)
        return true
    }

    /** Returns from a section screen to the list, restoring its scroll. */
    fun showList() {
        if (openSection == null) return
        openSection = null
        applyState()
        scrollHost?.post { scrollHost?.scrollTo(0, listScrollY) }
        refreshValues()
    }

    /** System Back inside a section screen goes to the list, not out of Settings. */
    fun handleBack(): Boolean {
        if (openSection == null) return false
        showList()
        return true
    }

    private fun registerBackCallback() {
        val activity = ui.settingsActivity() as? ComponentActivity ?: return
        val callback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                showList()
            }
        }
        backCallback = callback
        activity.onBackPressedDispatcher.addCallback(activity, callback)
    }

    /**
     * Settings host shown/hidden (bottom navigation). The section back
     * callback must only intercept system Back while Settings is on
     * screen; otherwise it would swallow Back on chat after the user
     * leaves a section screen via the navigation bar.
     */
    fun onSettingsVisibilityChanged(open: Boolean) {
        settingsVisible = open
        backCallback?.isEnabled = open && openSection != null
    }

    /** Heading of the open section screen, for recreate restore; null on the list. */
    fun openSectionHeading(): String? = openSection?.heading

    fun refreshValues() {
        for ((view, supplier) in valueViews) {
            val next = runCatching { supplier() }.getOrDefault("")
            if (view.text.toString() != next) view.text = next
        }
    }

    private fun open(section: Section) {
        if (openSection == null) {
            listScrollY = scrollHost?.scrollY ?: 0
        }
        openSection = section
        applyState()
        scrollHost?.post { scrollHost?.scrollTo(0, 0) }
    }

    private fun applyState() {
        val open = openSection
        backCallback?.isEnabled = settingsVisible && open != null
        backButton?.visibility = if (open == null) View.GONE else View.VISIBLE
        titleView?.text = if (open == null) {
            ui.getString(R.string.settings_title)
        } else {
            titleCase(open.heading)
        }
        searchContainer?.visibility = if (open == null) View.VISIBLE else View.GONE
        val anyRowVisible = applySectionVisibility(open)
        applyListChrome(open, anyRowVisible)
    }

    /** Shows the open section screen, or the matching list rows. */
    private fun applySectionVisibility(open: Section?): Boolean {
        var anyRowVisible = false
        for (section in sections) {
            section.view.visibility = if (section === open) View.VISIBLE else View.GONE
            val rowVisible = open == null && matchesQuery(section)
            section.row?.visibility = if (rowVisible) View.VISIBLE else View.GONE
            section.divider?.visibility = if (rowVisible) View.VISIBLE else View.GONE
            if (rowVisible) anyRowVisible = true
        }
        return anyRowVisible
    }

    private fun applyListChrome(open: Section?, anyRowVisible: Boolean) {
        val listVisible = open == null
        normalHeading?.visibility =
            if (listVisible && groupHasVisibleRow(advanced = false)) View.VISIBLE else View.GONE
        advancedHeading?.visibility =
            if (listVisible && groupHasVisibleRow(advanced = true)) View.VISIBLE else View.GONE
        normalIndex?.visibility = if (listVisible) View.VISIBLE else View.GONE
        advancedIndex?.visibility = if (listVisible) View.VISIBLE else View.GONE
        // The group containers themselves stay visible: a section screen
        // lives inside its group, the other group is empty air either way.
        val showNoResults = listVisible && query.isNotBlank() && !anyRowVisible
        noResults?.visibility = if (showNoResults) View.VISIBLE else View.GONE
    }

    private fun groupHasVisibleRow(advanced: Boolean): Boolean =
        sections.any { it.advanced == advanced && matchesQuery(it) }

    private fun matchesQuery(section: Section): Boolean =
        query.isBlank() || normalize(collectText(section.view)).contains(query)

    private fun collectSections(group: LinearLayout?, advanced: Boolean) {
        if (group == null) return
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            val heading = (child as? LinearLayout)
                ?.let { (it.getChildAt(0) as? TextView)?.text?.toString() }
                .orEmpty()
            if (heading.isNotBlank()) {
                child.tag = CARD_TAG
                // The section screen title carries the heading; the card
                // kicker would duplicate it on the same screen.
                (child as LinearLayout).getChildAt(0).visibility = View.GONE
                sections.add(Section(child, heading, advanced))
            }
        }
    }

    private fun mountIndex(
        group: LinearLayout?,
        advanced: Boolean,
        valuesByHeading: Map<String, () -> String>,
    ): LinearLayout? {
        val groupSections = sections.filter { it.advanced == advanced }
        if (group == null || groupSections.isEmpty()) return null
        val index = LinearLayout(ui.settingsActivity())
        index.orientation = LinearLayout.VERTICAL
        index.tag = INDEX_TAG
        index.setPadding(0, 0, 0, ui.dp(16))
        for (section in groupSections) {
            val row = indexRow(section, valuesByHeading)
            section.row = row
            index.addView(row)
            val line = View(ui.settingsActivity())
            line.setBackgroundColor(StillwaterUi.BORDER_SUBTLE)
            section.divider = line
            index.addView(line, LinearLayout.LayoutParams(-1, maxOf(1, ui.dp(1))))
        }
        // After the group heading, before the first (hidden) card.
        group.addView(index, 1)
        return index
    }

    private fun indexRow(section: Section, valuesByHeading: Map<String, () -> String>): View {
        val row = LinearLayout(ui.settingsActivity())
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = maxOf(ui.dp(48), InterfaceSize.minTouchPx(ui.settingsActivity()))
        row.isClickable = true
        row.isFocusable = true
        row.tag = ROW_TAG_PREFIX + section.heading
        row.contentDescription = titleCase(section.heading)
        val title = ui.label(titleCase(section.heading), 16, StillwaterUi.INK)
        title.typeface = StillwaterUi.sansMedium(ui.settingsActivity())
        StillwaterReadable.prepareWrappingLabel(title)
        row.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        val supplier = valuesByHeading[section.heading]
        if (supplier != null) {
            val value = ui.label("", 14, StillwaterUi.MUTED)
            value.gravity = Gravity.END
            StillwaterReadable.prepareWrappingLabel(value)
            valueViews.add(value to supplier)
            row.addView(value, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val chevron = ui.label("›", 20, StillwaterUi.MUTED)
        chevron.setPadding(ui.dp(8), 0, 0, 0)
        row.addView(chevron)
        row.setOnClickListener { open(section) }
        return row
    }

    private fun collectText(view: View): String {
        val out = StringBuilder()
        fun walk(v: View) {
            if (v is TextView) {
                out.append(v.text).append(' ')
                v.hint?.let { out.append(it).append(' ') }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(view)
        return out.toString()
    }

    companion object {
        private const val CARD_TAG = "settings_card"
        private const val INDEX_TAG = "settings_index"

        /** Row tag prefix; the E2E helper finds a section row by heading. */
        const val ROW_TAG_PREFIX = "settings_row:"

        /** Lowercase + strip diacritics so search works without a Polish keyboard. */
        internal fun normalize(raw: String): String {
            val decomposed = Normalizer.normalize(raw.trim(), Normalizer.Form.NFD)
            return decomposed
                .replace(Regex("\\p{Mn}+"), "")
                .replace('ł', 'l').replace('Ł', 'L')
                .lowercase(Locale.ROOT)
        }

        /** Card kickers are ALL-CAPS; list rows and screen titles read as sentences while preserving known acronyms. */
        internal fun titleCase(heading: String): String {
            val lower = heading.lowercase(Locale.getDefault())
            return lower
                .replaceFirstChar { it.titlecase(Locale.getDefault()) }
                .replace(Regex("\\bmcp\\b", RegexOption.IGNORE_CASE), "MCP")
        }
    }
}
