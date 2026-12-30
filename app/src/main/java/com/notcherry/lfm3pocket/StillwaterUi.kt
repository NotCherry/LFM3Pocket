package com.notcherry.lfm3pocket

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.util.function.Consumer

/**
 * Shared Stillwater colors, window-inset helpers, and stateful chrome for View screens.
 *
 * This is the allowlisted token file for the zero ad-hoc hex colors rule
 * (`.github/scripts/check-ui-tokens.py` / ADR 0013): the ARGB literals below are the
 * tokens themselves, and no other hex colors may be introduced here or elsewhere.
 * ARGB values exceed `Int.MAX_VALUE`, so they are `@JvmField val … .toInt()` rather
 * than `const val`; the hex spelling is preserved for the token-sync checks.
 */
internal object StillwaterUi {
    @JvmField val SURFACE = 0xFF0E0E0C.toInt()
    @JvmField val RAISED = 0xFF161614.toInt()
    @JvmField val OVERLAY = 0xFF1C1C18.toInt()
    @JvmField val CODE_BG = 0xFF0A0A09.toInt()
    @JvmField val INK = 0xFFF3EFE6.toInt()
    @JvmField val SOFT = 0xFFC9C2B4.toInt()
    @JvmField val MUTED = 0xFF8F897C.toInt()
    @JvmField val DISABLED = 0xFFA39E92.toInt()
    @JvmField val CANDLE = 0xFFE6C27A.toInt()
    @JvmField val CANDLE_PRESSED = 0xFFD2AE66.toInt()
    @JvmField val CANDLE_INK = 0xFF1C1508.toInt()
    @JvmField val DANGER = 0xFFE08A78.toInt()
    @JvmField val WARN = 0xFFC4A35A.toInt()
    @JvmField val OK = 0xFF9DBEA4.toInt()
    @JvmField val LINE = 0xFF2C2B28.toInt()
    @JvmField val BORDER_SUBTLE = 0xFF23221F.toInt()
    @JvmField val BORDER_STRONG = 0xFF4A473F.toInt()
    @JvmField val PRESSED_FILL = 0xFF22211D.toInt()

    // @JvmName keeps the exact JVM name: internal members are otherwise
    // name-mangled, which would break the Java callers.
    @JvmStatic
    @JvmName("serif")
    internal fun serif(context: Context): Typeface {
        val face = ResourcesCompat.getFont(context, R.font.noto_serif_display_regular)
        return face ?: Typeface.SERIF
    }

    @JvmStatic
    @JvmName("sans")
    internal fun sans(context: Context): Typeface {
        val face = ResourcesCompat.getFont(context, R.font.inter_regular)
        return face ?: Typeface.SANS_SERIF
    }

    @JvmStatic
    @JvmName("sansMedium")
    internal fun sansMedium(context: Context): Typeface {
        val face = ResourcesCompat.getFont(context, R.font.inter_medium)
        return face ?: Typeface.SANS_SERIF
    }

    @JvmStatic
    @JvmName("mono")
    internal fun mono(context: Context): Typeface {
        val face = ResourcesCompat.getFont(context, R.font.jetbrains_mono_regular)
        return face ?: Typeface.MONOSPACE
    }

    /**
     * Configures dark Stillwater system bars and applies status-bar, navigation-bar, and IME
     * keyboard insets on top of the base content padding (critical for Android 15 targetSdk 35).
     */
    @JvmStatic
    @JvmName("applySystemAndImeInsets")
    internal fun applySystemAndImeInsets(
        activity: Activity,
        root: View,
        baseLeftPx: Int,
        baseTopPx: Int,
        baseRightPx: Int,
        baseBottomPx: Int,
    ) {
        applySystemAndImeInsets(activity, root, baseLeftPx, baseTopPx, baseRightPx, baseBottomPx, null)
    }

    @Suppress("LongParameterList") // Base padding + IME callback + inset ownership.
    @JvmStatic
    @JvmName("applySystemAndImeInsets")
    internal fun applySystemAndImeInsets(
        activity: Activity,
        root: View,
        baseLeftPx: Int,
        baseTopPx: Int,
        baseRightPx: Int,
        baseBottomPx: Int,
        onImeVisibilityChanged: Consumer<Boolean>?,
        bottomInsetOwnedByChild: Boolean = false,
    ) {
        val window = activity.window
        if (window != null) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            if (AndroidPermissionGate.usesLegacySystemBarColorApis(Build.VERSION.SDK_INT)) {
                window.statusBarColor = SURFACE
                window.navigationBarColor = SURFACE
            }
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        }
        root.setPadding(baseLeftPx, baseTopPx, baseRightPx, baseBottomPx)
        // Single-pass insets: one listener, base padding + systemBars|ime, consumed once
        // (no double status-bar/IME padding on API 26-34).
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime(),
            )
            // When the bottom navigation bar owns the navigation-bar
            // inset (it pads itself, like every Compose host), the root
            // only takes the IME inset so the bar sits at identical
            // bounds on chat/settings and on Home/Tasks/History.
            val bottomInset = if (bottomInsetOwnedByChild) {
                windowInsets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            } else {
                insets.bottom
            }
            view.setPadding(
                baseLeftPx + insets.left,
                baseTopPx + insets.top,
                baseRightPx + insets.right,
                baseBottomPx + bottomInset,
            )
            onImeVisibilityChanged?.accept(windowInsets.isVisible(WindowInsetsCompat.Type.ime()))
            // When a child owns the bottom inset, insets must keep
            // flowing to it: the Compose bottom navigation inside the
            // Views shell reads navigationBarsPadding from them, and
            // consuming here left it at zero under the system bar.
            if (bottomInsetOwnedByChild) windowInsets else WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun dpPx(context: Context, dp: Float): Float =
        dp * context.resources.displayMetrics.density

    private fun strokePx(context: Context): Int =
        Math.max(1, Math.round(context.resources.displayMetrics.density))

    private fun box(context: Context, fillColor: Int, borderColor: Int): GradientDrawable =
        box(context, fillColor, borderColor, 12f)

    private fun box(
        context: Context,
        fillColor: Int,
        borderColor: Int,
        radiusDp: Float,
    ): GradientDrawable {
        val shape = GradientDrawable()
        shape.cornerRadius = dpPx(context, radiusDp)
        shape.setColor(fillColor)
        if (borderColor != Color.TRANSPARENT) {
            shape.setStroke(strokePx(context), borderColor)
        }
        return shape
    }

    private fun enabledTextColors(enabledColor: Int, disabledColor: Int): ColorStateList =
        ColorStateList(
            arrayOf(
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(),
            ),
            intArrayOf(disabledColor, enabledColor),
        )

    @JvmStatic
    @JvmName("primary")
    internal fun primary(button: Button) {
        val context = button.context
        button.isAllCaps = false
        button.backgroundTintList = null
        val bg = StateListDrawable()
        bg.addState(intArrayOf(-android.R.attr.state_enabled), box(context, RAISED, LINE))
        bg.addState(intArrayOf(android.R.attr.state_pressed), box(context, CANDLE_PRESSED, Color.TRANSPARENT))
        bg.addState(intArrayOf(), box(context, CANDLE, Color.TRANSPARENT))
        button.background = bg
        button.setTextColor(enabledTextColors(CANDLE_INK, DISABLED))
        button.typeface = sansMedium(context)
    }

    @JvmStatic
    @JvmName("quiet")
    internal fun quiet(button: Button) {
        val context = button.context
        button.isAllCaps = false
        button.backgroundTintList = null
        val bg = StateListDrawable()
        bg.addState(intArrayOf(android.R.attr.state_pressed), box(context, PRESSED_FILL, Color.TRANSPARENT))
        bg.addState(intArrayOf(), box(context, Color.TRANSPARENT, Color.TRANSPARENT))
        button.background = bg
        button.setTextColor(enabledTextColors(SOFT, DISABLED))
        button.typeface = sansMedium(context)
    }

    /** Subtle elevated surface with a 1dp hairline border for Settings cards and actions. */
    @JvmStatic
    @JvmName("outlined")
    internal fun outlined(button: Button) {
        val context = button.context
        button.isAllCaps = false
        button.backgroundTintList = null
        val bg = StateListDrawable()
        bg.addState(intArrayOf(-android.R.attr.state_enabled), box(context, SURFACE, BORDER_SUBTLE))
        bg.addState(intArrayOf(android.R.attr.state_pressed), box(context, PRESSED_FILL, BORDER_STRONG))
        bg.addState(intArrayOf(), box(context, OVERLAY, LINE))
        button.background = bg
        button.setTextColor(enabledTextColors(INK, DISABLED))
        button.typeface = sansMedium(context)
        StillwaterReadable.setTextSizeSp(button, 14.5f)
    }

    /** Quiet tonal pill for secondary chat utility bar actions (Attach, Voice, Speak). */
    @JvmStatic
    @JvmName("quietPill")
    internal fun quietPill(button: Button, active: Boolean) {
        val context = button.context
        button.isAllCaps = false
        button.backgroundTintList = null
        val bg = StateListDrawable()
        bg.addState(intArrayOf(-android.R.attr.state_enabled), box(context, SURFACE, BORDER_SUBTLE))
        bg.addState(intArrayOf(android.R.attr.state_pressed), box(context, PRESSED_FILL, BORDER_STRONG))
        if (active) {
            bg.addState(intArrayOf(), box(context, OVERLAY, CANDLE))
            button.setTextColor(enabledTextColors(CANDLE, DISABLED))
        } else {
            bg.addState(intArrayOf(), box(context, RAISED, LINE))
            button.setTextColor(enabledTextColors(SOFT, DISABLED))
        }
        button.background = bg
        button.typeface = sansMedium(context)
    }

    /** Rounded segmented switcher track wrapping two or more segmented buttons. */
    @JvmStatic
    @JvmName("segmentedTrack")
    internal fun segmentedTrack(track: LinearLayout) {
        val context = track.context
        val pad = Math.round(dpPx(context, 4f))
        track.background = box(context, RAISED, BORDER_SUBTLE, 16f)
        track.setPadding(pad, pad, pad, pad)
    }

    /** Emphasized candle-text outlined action (e.g. model import / open). */
    @JvmStatic
    @JvmName("accentOutlined")
    internal fun accentOutlined(button: Button) {
        val context = button.context
        button.isAllCaps = false
        button.backgroundTintList = null
        val bg = StateListDrawable()
        bg.addState(intArrayOf(-android.R.attr.state_enabled), box(context, SURFACE, BORDER_SUBTLE))
        bg.addState(intArrayOf(android.R.attr.state_pressed), box(context, PRESSED_FILL, CANDLE))
        bg.addState(intArrayOf(), box(context, OVERLAY, BORDER_STRONG))
        button.background = bg
        button.setTextColor(enabledTextColors(CANDLE, DISABLED))
        button.typeface = sansMedium(context)
        StillwaterReadable.setTextSizeSp(button, 14.5f)
    }

    /** Unified Stillwater segmented picker state (selected = candle fill, unselected = quiet). */
    @JvmStatic
    @JvmName("segmented")
    internal fun segmented(button: Button?, selected: Boolean) {
        if (button == null) return
        button.isSelected = selected
        if (selected) {
            primary(button)
            StillwaterReadable.setTextSizeSp(button, 14.5f)
        } else {
            outlined(button)
        }
    }

    /** Outlined destructive/reset control whose disabled state drops cleanly to muted charcoal. */
    @JvmStatic
    @JvmName("dangerOutlined")
    internal fun dangerOutlined(button: Button) {
        val context = button.context
        button.isAllCaps = false
        button.backgroundTintList = null
        val bg = StateListDrawable()
        bg.addState(intArrayOf(-android.R.attr.state_enabled), box(context, SURFACE, LINE))
        bg.addState(intArrayOf(android.R.attr.state_pressed), box(context, PRESSED_FILL, DANGER))
        bg.addState(intArrayOf(), box(context, OVERLAY, DANGER))
        button.background = bg
        button.setTextColor(enabledTextColors(DANGER, DISABLED))
        button.typeface = sansMedium(context)
        StillwaterReadable.setTextSizeSp(button, 14.5f)
    }

    /** Quiet borderless destructive text action matching Compose `dangerTextColors()`. */
    @JvmStatic
    @JvmName("dangerQuiet")
    internal fun dangerQuiet(button: Button) {
        val context = button.context
        button.isAllCaps = false
        button.backgroundTintList = null
        val bg = StateListDrawable()
        bg.addState(intArrayOf(android.R.attr.state_pressed), box(context, PRESSED_FILL, Color.TRANSPARENT))
        bg.addState(intArrayOf(), box(context, Color.TRANSPARENT, Color.TRANSPARENT))
        button.background = bg
        button.setTextColor(enabledTextColors(DANGER, DISABLED))
        button.typeface = sansMedium(context)
        StillwaterReadable.setTextSizeSp(button, 14.5f)
    }

    @JvmStatic
    @JvmName("tintStatefulIcon")
    internal fun tintStatefulIcon(button: Button) {
        button.compoundDrawableTintList = enabledTextColors(SOFT, DISABLED)
    }

    /** Chalk text, candle caret, and a light hint. Disabled text stays above WCAG AA. */
    @JvmStatic
    @JvmName("styleInput")
    internal fun styleInput(field: EditText) {
        field.setTextColor(enabledTextColors(INK, DISABLED))
        field.setHintTextColor(MUTED)
        field.highlightColor = 0x66E6C27A
        field.setLinkTextColor(CANDLE)
        if (Build.VERSION.SDK_INT >= 29) {
            val cursor = GradientDrawable()
            cursor.setColor(CANDLE)
            cursor.setSize(
                Math.max(2, (2 * field.resources.displayMetrics.density).toInt()),
                0,
            )
            field.textCursorDrawable = cursor
        }
    }

    /** Framed input box (`surface` recessed + `1dp` border, `borderStrong` when focused). */
    @JvmStatic
    @JvmName("styleBoxedInput")
    internal fun styleBoxedInput(field: EditText) {
        val context = field.context
        styleInput(field)
        field.backgroundTintList = null
        val bg = StateListDrawable()
        bg.addState(intArrayOf(android.R.attr.state_focused), box(context, SURFACE, BORDER_STRONG))
        bg.addState(intArrayOf(), box(context, SURFACE, LINE))
        field.background = bg
        val padH = Math.round(14 * context.resources.displayMetrics.density)
        val padV = Math.round(12 * context.resources.displayMetrics.density)
        field.setPadding(padH, padV, padH, padV)
    }

    @JvmStatic
    @JvmName("styleCheck")
    internal fun styleCheck(box: CheckBox) {
        val context = box.context
        val density = context.resources.displayMetrics.density
        box.setTextColor(enabledTextColors(INK, DISABLED))
        box.buttonTintList = ContextCompat.getColorStateList(context, R.color.still_control)
        box.highlightColor = 0x66E6C27A
        box.typeface = sans(context)
        StillwaterReadable.setTextSizeSp(box, 15.5f)
        box.setLineSpacing(0f, 1.25f)
        box.minHeight = Math.round(48 * density)
        val padStart = Math.round(8 * density)
        val padV = Math.round(8 * density)
        box.setPaddingRelative(padStart, padV, 0, padV)
    }

    /** Creates an elevated Stillwater Settings section card with generous padding and bottom separation. */
    @JvmStatic
    @JvmName("settingsCard")
    internal fun settingsCard(parent: LinearLayout, kickerText: String?): LinearLayout {
        val context = parent.context
        val density = context.resources.displayMetrics.density
        val pad = Math.round(14 * density)
        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.background = box(context, RAISED, BORDER_SUBTLE, 16f)
        card.setPadding(pad, pad, pad, pad)
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        params.bottomMargin = Math.round(16 * density)
        parent.addView(card, params)
        if (kickerText != null && kickerText.isNotEmpty()) {
            val kicker = TextView(context)
            kicker.text = kickerText
            StillwaterReadable.setTextSizeSp(kicker, 12f)
            kicker.setTextColor(MUTED)
            kicker.typeface = sansMedium(context)
            kicker.letterSpacing = 0.12f
            kicker.setPadding(0, 0, 0, Math.round(10 * density))
            StillwaterReadable.prepareWrappingLabel(kicker)
            card.addView(kicker)
        }
        return card
    }

    /**
     * Borderless Settings section sitting directly on SURFACE (#0E0E0C) per the
     * 2A Pill & Hairline standard (`docs/design-standards.md`). Keeps the leading
     * kicker TextView at child index 0 so [SettingsNavigationController] indexes
     * and hides it cleanly when opened as a sub-screen.
     */
    @JvmStatic
    @JvmName("settingsFlatSection")
    internal fun settingsFlatSection(parent: LinearLayout, kickerText: String?): LinearLayout {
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
        if (kickerText != null && kickerText.isNotEmpty()) {
            section.addView(settingsMutedKickerView(context, kickerText))
        }
        return section
    }

    /** Muted uppercase section kicker matching the Settings index (`NORMAL` / `ADVANCED`). */
    @JvmStatic
    @JvmName("settingsMutedKickerView")
    internal fun settingsMutedKickerView(context: Context, text: String): TextView {
        val density = context.resources.displayMetrics.density
        val kicker = TextView(context)
        kicker.text = text
        StillwaterReadable.setTextSizeSp(kicker, 12f)
        kicker.setTextColor(MUTED)
        kicker.typeface = sansMedium(context)
        kicker.letterSpacing = 0.11f
        kicker.setPadding(0, Math.round(8 * density), 0, Math.round(4 * density))
        StillwaterReadable.prepareWrappingLabel(kicker)
        return kicker
    }

    /**
     * Flat Settings-list action row wrapping a real [Button] (so existing
     * `findViewById` / `TextView` E2E contracts stay intact) with a quiet
     * trailing value tag, chevron, and 1dp [BORDER_SUBTLE] hairline underneath.
     */
    @JvmStatic
    @JvmName("settingsLedgerRowButton")
    internal fun settingsLedgerRowButton(
        parent: LinearLayout,
        button: Button,
        trailingTag: String?,
        showDivider: Boolean = true,
    ): LinearLayout {
        val context = parent.context
        val density = context.resources.displayMetrics.density
        val minHeightPx = Math.max(Math.round(48 * density), InterfaceSize.minTouchPx(context))
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = android.view.Gravity.CENTER_VERTICAL
        row.minimumHeight = minHeightPx
        val bg = StateListDrawable()
        bg.addState(intArrayOf(android.R.attr.state_pressed), box(context, PRESSED_FILL, Color.TRANSPARENT, 0f))
        bg.addState(intArrayOf(), box(context, Color.TRANSPARENT, Color.TRANSPARENT, 0f))
        row.background = bg

        button.isAllCaps = false
        button.backgroundTintList = null
        button.background = null
        button.gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
        button.setTextColor(enabledTextColors(INK, DISABLED))
        button.typeface = sansMedium(context)
        StillwaterReadable.setTextSizeSp(button, 16f)
        button.setPadding(0, Math.round(10 * density), Math.round(8 * density), Math.round(10 * density))
        StillwaterReadable.prepareWrappingControl(button, minHeightPx)
        row.addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        if (!trailingTag.isNullOrEmpty()) {
            val tag = TextView(context)
            tag.text = trailingTag
            StillwaterReadable.setTextSizeSp(tag, 14f)
            tag.setTextColor(MUTED)
            tag.typeface = sans(context)
            StillwaterReadable.prepareWrappingLabel(tag)
            row.addView(tag)
        }
        val chevron = TextView(context)
        chevron.text = "›"
        StillwaterReadable.setTextSizeSp(chevron, 20f)
        chevron.setTextColor(MUTED)
        chevron.setPadding(Math.round(8 * density), 0, 0, 0)
        row.addView(chevron)
        row.setOnClickListener { if (button.isEnabled) button.performClick() }

        parent.addView(
            row,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        if (showDivider) {
            val line = View(context)
            line.setBackgroundColor(BORDER_SUBTLE)
            parent.addView(
                line,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    Math.max(1, Math.round(density)),
                ),
            )
        }
        return row
    }

    /** Muted hairline-topped footnote matching the History privacy footer. */
    @JvmStatic
    @JvmName("settingsFootnote")
    internal fun settingsFootnote(parent: LinearLayout, text: String): TextView {
        val context = parent.context
        val density = context.resources.displayMetrics.density
        val line = View(context)
        line.setBackgroundColor(BORDER_SUBTLE)
        val lineParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            Math.max(1, Math.round(density)),
        )
        lineParams.topMargin = Math.round(20 * density)
        parent.addView(line, lineParams)
        val note = TextView(context)
        note.text = text
        StillwaterReadable.setTextSizeSp(note, 13f)
        note.setTextColor(MUTED)
        note.typeface = sans(context)
        note.setLineSpacing(0f, 1.32f)
        note.setPadding(0, Math.round(12 * density), 0, Math.round(8 * density))
        StillwaterReadable.prepareWrappingLabel(note)
        parent.addView(note)
        return note
    }

    /** Subtle hairline divider separating logical sub-groups inside a Settings card. */
    @JvmStatic
    @JvmName("settingsDivider")
    internal fun settingsDivider(card: LinearLayout): View {
        val context = card.context
        val density = context.resources.displayMetrics.density
        val line = View(context)
        line.setBackgroundColor(BORDER_SUBTLE)
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            Math.max(1, Math.round(density)),
        )
        params.topMargin = Math.round(16 * density)
        params.bottomMargin = Math.round(14 * density)
        card.addView(line, params)
        return line
    }

    /** Readable mobile-scale helper copy inside Settings cards. */
    @JvmStatic
    @JvmName("settingsHelp")
    internal fun settingsHelp(card: LinearLayout, text: String?): TextView {
        val context = card.context
        val density = context.resources.displayMetrics.density
        val help = TextView(context)
        help.text = text
        StillwaterReadable.setTextSizeSp(help, 13.5f)
        help.setTextColor(SOFT)
        help.typeface = sans(context)
        help.setLineSpacing(0f, 1.32f)
        help.setPadding(0, Math.round(4 * density), 0, Math.round(8 * density))
        StillwaterReadable.prepareWrappingLabel(help)
        card.addView(help)
        return help
    }

    /** Readable recessed monospace output block (benchmark / crash log / build info). */
    @JvmStatic
    @JvmName("styleCodeBlock")
    internal fun styleCodeBlock(view: TextView) {
        val context = view.context
        val density = context.resources.displayMetrics.density
        view.typeface = mono(context)
        StillwaterReadable.setTextSizeSp(view, 13.5f)
        view.setLineSpacing(0f, 1.3f)
        view.background = box(context, CODE_BG, BORDER_SUBTLE, 8f)
        val padH = Math.round(14 * density)
        val padV = Math.round(12 * density)
        view.setPadding(padH, padV, padH, padV)
    }

    /** Applies Stillwater border, serif title, and mixed-case button styling to a shown AlertDialog. */
    @JvmStatic
    @JvmName("showDialog")
    internal fun showDialog(builder: AlertDialog.Builder): AlertDialog {
        val dialog = builder.create()
        dialog.show()
        val context = dialog.context
        val window = dialog.window
        if (window != null) {
            window.setBackgroundDrawable(box(context, OVERLAY, LINE, 16f))
        }
        val titleId = context.resources.getIdentifier("alertTitle", "id", "android")
        if (titleId != 0) {
            val titleView: View? = dialog.findViewById(titleId)
            if (titleView is TextView) {
                titleView.typeface = serif(context)
                titleView.setTextColor(INK)
            }
        }
        val pos = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        if (pos != null) {
            pos.isAllCaps = false
            pos.typeface = sansMedium(context)
            pos.setTextColor(CANDLE)
        }
        val neg = dialog.getButton(DialogInterface.BUTTON_NEGATIVE)
        if (neg != null) {
            neg.isAllCaps = false
            neg.typeface = sansMedium(context)
            neg.setTextColor(SOFT)
        }
        val neu = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
        if (neu != null) {
            neu.isAllCaps = false
            neu.typeface = sansMedium(context)
            neu.setTextColor(SOFT)
        }
        return dialog
    }
}
