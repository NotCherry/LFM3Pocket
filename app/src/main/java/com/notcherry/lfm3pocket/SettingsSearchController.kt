package com.notcherry.lfm3pocket

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.Normalizer
import java.util.Locale

/**
 * Batch 5 (UI audit panels 7-8): Settings search + section index rows.
 *
 * Search filters the already-mounted section cards in both Normal and
 * Advanced by their visible text (diacritic-insensitive, so "jezyk" finds
 * "JĘZYK"); clearing the query restores the Normal/Advanced mode exactly.
 * The index at the top of each group is typographic rows of
 * title + current value + chevron; tapping a row scrolls to that section.
 * File details stay inside the Model section — the index only ever shows
 * human values, never file names.
 */
internal class SettingsSearchController(
    private val ui: SettingsUiFactory,
    private val normalGroup: LinearLayout,
    private val advancedGroup: LinearLayout,
    private val scroll: ScrollView,
    private val mode: SettingsModeController,
    private val valuesByHeading: Map<String, () -> String>,
) {
    private data class Card(val view: View, val heading: String, val advanced: Boolean)

    private val cards = mutableListOf<Card>()
    private val valueViews = mutableListOf<Pair<TextView, () -> String>>()
    private var noResults: TextView? = null
    private var searching = false

    fun mount(settingsRoot: LinearLayout) {
        collectCards(normalGroup, advanced = false)
        collectCards(advancedGroup, advanced = true)
        mountIndex(normalGroup, advanced = false)
        mountIndex(advancedGroup, advanced = true)

        val container = LinearLayout(ui.settingsActivity())
        container.orientation = LinearLayout.VERTICAL
        // Root already carries 16dp insets; +12dp reaches the 28dp margin.
        container.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(4))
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
                applyQuery(s?.toString().orEmpty())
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
        refreshValues()
    }

    /** Scrolls to one section by its heading, switching group if needed. */
    fun showSection(heading: String) {
        val card = cards.firstOrNull { normalize(it.heading) == normalize(heading) } ?: return
        scrollToCard(card)
    }

    fun refreshValues() {
        for ((view, supplier) in valueViews) {
            view.text = runCatching { supplier() }.getOrDefault("")
        }
    }

    private fun collectCards(group: LinearLayout, advanced: Boolean) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            val heading = (child as? LinearLayout)
                ?.let { (it.getChildAt(0) as? TextView)?.text?.toString() }
                .orEmpty()
            if (heading.isNotBlank()) {
                child.tag = CARD_TAG
                cards.add(Card(child, heading, advanced))
            }
        }
    }

    private fun mountIndex(group: LinearLayout, advanced: Boolean) {
        val groupCards = cards.filter { it.advanced == advanced }
        if (groupCards.isEmpty()) return
        val index = LinearLayout(ui.settingsActivity())
        index.orientation = LinearLayout.VERTICAL
        index.tag = INDEX_TAG
        index.setPadding(ui.dp(12), 0, ui.dp(12), ui.dp(16))
        for (card in groupCards) {
            index.addView(indexRow(card))
            val line = View(ui.settingsActivity())
            line.setBackgroundColor(StillwaterUi.BORDER_SUBTLE)
            index.addView(line, LinearLayout.LayoutParams(-1, maxOf(1, ui.dp(1))))
        }
        // After the group hint label, before the first card.
        group.addView(index, 1)
    }

    private fun indexRow(card: Card): View {
        val row = LinearLayout(ui.settingsActivity())
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = maxOf(ui.dp(48), InterfaceSize.minTouchPx(ui.settingsActivity()))
        row.isClickable = true
        row.isFocusable = true
        row.contentDescription = card.heading
        val title = ui.label(titleCase(card.heading), 16, StillwaterUi.INK)
        title.typeface = StillwaterUi.sansMedium(ui.settingsActivity())
        StillwaterReadable.prepareWrappingLabel(title)
        row.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        val supplier = valuesByHeading[card.heading]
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
        row.setOnClickListener { scrollToCard(card) }
        return row
    }

    private fun scrollToCard(card: Card) {
        if (mode.isAdvancedMode() != card.advanced) {
            mode.setAdvancedMode(card.advanced, true)
        }
        scroll.post {
            val rect = android.graphics.Rect(0, 0, card.view.width, card.view.height)
            runCatching {
                scroll.offsetDescendantRectToMyCoords(card.view, rect)
                scroll.smoothScrollTo(0, maxOf(0, rect.top - ui.dp(8)))
            }
        }
    }

    private fun applyQuery(raw: String) {
        val query = normalize(raw)
        if (query.isBlank()) {
            if (!searching) return
            searching = false
            for (card in cards) card.view.visibility = View.VISIBLE
            setNonCardChildrenVisible(normalGroup, true)
            setNonCardChildrenVisible(advancedGroup, true)
            noResults?.visibility = View.GONE
            mode.setSearchActive(false)
            return
        }
        searching = true
        mode.setSearchActive(true)
        setNonCardChildrenVisible(normalGroup, false)
        setNonCardChildrenVisible(advancedGroup, false)
        var anyVisible = false
        for (card in cards) {
            val match = normalize(collectText(card.view)).contains(query)
            card.view.visibility = if (match) View.VISIBLE else View.GONE
            if (match) anyVisible = true
        }
        noResults?.visibility = if (anyVisible) View.GONE else View.VISIBLE
    }

    private fun setNonCardChildrenVisible(group: LinearLayout, visible: Boolean) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child.tag == CARD_TAG) continue
            child.visibility = if (visible) View.VISIBLE else View.GONE
        }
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

        /** Lowercase + strip diacritics so search works without a Polish keyboard. */
        internal fun normalize(raw: String): String {
            val decomposed = Normalizer.normalize(raw.trim(), Normalizer.Form.NFD)
            return decomposed
                .replace(Regex("\\p{Mn}+"), "")
                .replace('ł', 'l').replace('Ł', 'L')
                .lowercase(Locale.ROOT)
        }

        /** Card kickers are ALL-CAPS; index rows read as sentences. */
        internal fun titleCase(heading: String): String {
            val lower = heading.lowercase(Locale.getDefault())
            return lower.replaceFirstChar { it.titlecase(Locale.getDefault()) }
        }
    }
}
