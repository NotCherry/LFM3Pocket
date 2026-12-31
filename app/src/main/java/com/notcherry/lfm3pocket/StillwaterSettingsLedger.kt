package com.notcherry.lfm3pocket

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import java.util.Locale

/**
 * Borderless **2A Pill & Hairline** View helpers (`docs/design-standards.md`),
 * extracted so `StillwaterUi.kt` stays well under ADR 0070's 600-line ceiling.
 */
internal object StillwaterSettingsLedger {
    /**
     * Borderless Settings section sitting directly on SURFACE (#0E0E0C).
     * Keeps the leading kicker TextView at child index 0 so
     * [SettingsNavigationController] indexes and hides it cleanly.
     */
    @JvmStatic
    fun flatSection(parent: LinearLayout, kickerText: String?): LinearLayout {
        val context = parent.context
        val density = context.resources.displayMetrics.density
        val section = LinearLayout(context)
        section.orientation = LinearLayout.VERTICAL
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        params.bottomMargin = Math.round(16 * density)
        parent.addView(section, params)
        if (!kickerText.isNullOrEmpty()) {
            section.addView(mutedKicker(context, kickerText))
        }
        return section
    }

    /** Muted uppercase section kicker matching the Settings index (`NORMAL` / `ADVANCED`). */
    @JvmStatic
    fun mutedKicker(context: Context, text: String): TextView {
        val density = context.resources.displayMetrics.density
        val kicker = TextView(context)
        kicker.text = text.uppercase(Locale.getDefault())
        StillwaterReadable.setTextSizeSp(kicker, 12f)
        kicker.setTextColor(StillwaterUi.MUTED)
        kicker.typeface = StillwaterUi.sansMedium(context)
        kicker.letterSpacing = 0.11f
        kicker.setPadding(0, Math.round(8 * density), 0, Math.round(4 * density))
        StillwaterReadable.prepareWrappingLabel(kicker)
        ViewCompat.setAccessibilityHeading(kicker, true)
        return kicker
    }

    /**
     * Flat Settings-list action row wrapping a real [Button] (keeping existing
     * `findViewById` / `TextView` E2E contracts intact) with a quiet trailing
     * value tag, decorative chevron hidden from TalkBack, single focus target,
     * and an optional 1dp [StillwaterUi.BORDER_SUBTLE] hairline underneath.
     */
    @JvmStatic
    fun ledgerRowButton(
        parent: LinearLayout,
        button: Button,
        trailingTag: String?,
        showDivider: Boolean = true,
    ): LinearLayout {
        val context = parent.context
        val density = context.resources.displayMetrics.density
        val minHeightPx = Math.max(Math.round(48 * density), InterfaceSize.minTouchPx(context))
        val row = createLedgerRowContainer(context, minHeightPx)
        configureLedgerButton(button, context, minHeightPx, trailingTag)
        row.addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        appendTrailingDecorations(row, context, button, trailingTag, density)
        parent.addView(
            row,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        if (showDivider) appendHairline(parent, context, density)
        return row
    }

    private fun createLedgerRowContainer(context: Context, minHeightPx: Int): LinearLayout {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = minHeightPx
        row.isClickable = false
        row.isFocusable = false
        val bg = StateListDrawable()
        bg.addState(intArrayOf(android.R.attr.state_pressed), ColorDrawable(StillwaterUi.PRESSED_FILL))
        bg.addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        row.background = bg
        return row
    }

    private fun configureLedgerButton(
        button: Button,
        context: Context,
        minHeightPx: Int,
        trailingTag: String?,
    ) {
        val density = context.resources.displayMetrics.density
        button.isAllCaps = false
        button.backgroundTintList = null
        button.background = null
        button.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        button.setTextColor(
            ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(StillwaterUi.DISABLED, StillwaterUi.INK),
            ),
        )
        button.typeface = StillwaterUi.sansMedium(context)
        StillwaterReadable.setTextSizeSp(button, 16f)
        button.setPadding(0, Math.round(8 * density), Math.round(8 * density), Math.round(8 * density))
        StillwaterReadable.prepareWrappingControl(button, minHeightPx)
        button.contentDescription = if (trailingTag.isNullOrBlank()) {
            button.text
        } else {
            "${button.text}, $trailingTag"
        }
    }

    private fun appendTrailingDecorations(
        row: LinearLayout,
        context: Context,
        button: Button,
        trailingTag: String?,
        density: Float,
    ) {
        val forwardClick = View.OnClickListener { if (button.isEnabled) button.performClick() }
        if (!trailingTag.isNullOrEmpty()) {
            val tag = TextView(context)
            tag.text = trailingTag
            StillwaterReadable.setTextSizeSp(tag, 14f)
            tag.setTextColor(StillwaterUi.MUTED)
            tag.typeface = StillwaterUi.sans(context)
            tag.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            tag.isFocusable = false
            tag.setOnClickListener(forwardClick)
            StillwaterReadable.prepareWrappingLabel(tag)
            row.addView(tag)
        }
        val chevron = TextView(context)
        chevron.text = "›"
        StillwaterReadable.setTextSizeSp(chevron, 20f)
        chevron.setTextColor(StillwaterUi.MUTED)
        chevron.setPadding(Math.round(8 * density), 0, 0, 0)
        chevron.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        chevron.isFocusable = false
        chevron.setOnClickListener(forwardClick)
        row.addView(chevron)
    }

    private fun appendHairline(parent: LinearLayout, context: Context, density: Float) {
        val line = View(context)
        line.setBackgroundColor(StillwaterUi.BORDER_SUBTLE)
        parent.addView(
            line,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Math.max(1, Math.round(density)),
            ),
        )
    }

    /** Muted hairline-topped footnote matching the History privacy footer. */
    @JvmStatic
    fun footnote(parent: LinearLayout, text: String): TextView {
        val context = parent.context
        val density = context.resources.displayMetrics.density
        val line = View(context)
        line.setBackgroundColor(StillwaterUi.BORDER_SUBTLE)
        val lineParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            Math.max(1, Math.round(density)),
        )
        lineParams.topMargin = Math.round(8 * density)
        parent.addView(line, lineParams)
        val note = TextView(context)
        note.text = text
        StillwaterReadable.setTextSizeSp(note, 13f)
        note.setTextColor(StillwaterUi.MUTED)
        note.typeface = StillwaterUi.sans(context)
        note.setLineSpacing(0f, 1.32f)
        note.setPadding(0, Math.round(12 * density), 0, Math.round(8 * density))
        StillwaterReadable.prepareWrappingLabel(note)
        parent.addView(note)
        return note
    }
}
