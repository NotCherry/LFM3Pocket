package com.notcherry.lfm3pocket

import android.annotation.SuppressLint
import android.content.Context
import android.text.Layout
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Layout helpers so Stillwater chrome stays readable at large fontScale / display size
 * and on narrow widths. Prefer wrapping + minHeight over fixed heights or shrinking text.
 *
 * Side-by-side rows stay horizontal on typical phone widths (~360–411dp) at default font;
 * they stack only when fontScale is elevated or the screen is extremely narrow, because
 * WRAP_CONTENT height already keeps wrapped labels fully visible in a two-column row.
 */
internal object StillwaterReadable {
    /** Extreme narrow width (dp) — below a ~320dp “small phone” class. */
    const val STACK_BELOW_WIDTH_DP = 320
    const val STACK_AT_FONT_SCALE = 1.3f

    @JvmStatic
    fun shouldStack(context: Context): Boolean {
        val configuration = context.resources.configuration
        return shouldStack(configuration.fontScale, configuration.screenWidthDp)
    }

    /** Pure decision used by layout and JVM unit tests. */
    @JvmStatic
    fun shouldStack(fontScale: Float, widthDp: Int): Boolean =
        shouldStack(fontScale, widthDp, STACK_BELOW_WIDTH_DP, STACK_AT_FONT_SCALE)

    @JvmStatic
    fun shouldStack(
        fontScale: Float,
        widthDp: Int,
        stackBelowWidthDp: Int,
        stackAtFontScale: Float,
    ): Boolean {
        if (fontScale >= stackAtFontScale) return true
        return widthDp > 0 && widthDp < stackBelowWidthDp
    }

    @JvmStatic
    fun dp(context: Context, value: Int): Int =
        Math.round(value * context.resources.displayMetrics.density)

    /** Allow multi-line labels; never ellipsize chrome buttons. */
    @SuppressLint("WrongConstant")
    @JvmStatic
    fun prepareWrappingControl(view: TextView, minHeightPx: Int) {
        view.isSingleLine = false
        view.maxLines = 6
        view.ellipsize = null
        view.hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        view.breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
        if (minHeightPx > 0) view.minHeight = minHeightPx
        if (view is Button) {
            view.isAllCaps = false
        }
    }

    @JvmStatic
    fun prepareWrappingLabel(view: TextView) {
        view.isSingleLine = false
        view.maxLines = Int.MAX_VALUE
        view.ellipsize = null
    }

    /**
     * Adds [buttons] in a horizontal row, or stacked vertically when fontScale is
     * large or the width is extremely narrow. Heights are WRAP_CONTENT with a minHeight floor,
     * so wrapped labels stay fully visible even while side-by-side.
     */
    @JvmStatic
    fun addFlexibleButtonRow(
        parent: LinearLayout,
        context: Context,
        minHeightDp: Int,
        vararg buttons: Button?,
    ): LinearLayout = addFlexibleButtonRow(parent, context, minHeightDp, null as FloatArray?, *buttons)

    @JvmStatic
    fun addFlexibleButtonRow(
        parent: LinearLayout,
        context: Context,
        minHeightDp: Int,
        weights: FloatArray?,
        vararg buttons: Button?,
    ): LinearLayout {
        val stack = shouldStack(context)
        val row = LinearLayout(context)
        row.orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        val minHeightPx = maxOf(dp(context, minHeightDp), InterfaceSize.minTouchPx(context))
        for (i in buttons.indices) {
            val button = buttons[i] ?: throw NullPointerException()
            prepareWrappingControl(button, minHeightPx)
            val params: LinearLayout.LayoutParams
            if (stack) {
                params = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                if (i > 0) params.topMargin = dp(context, 10)
            } else {
                val weight = if (weights != null && i < weights.size) weights[i] else 1f
                params = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    weight,
                )
                if (i > 0) params.leftMargin = dp(context, 8)
            }
            row.addView(button, params)
        }
        val rowParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        rowParams.topMargin = dp(context, 8)
        parent.addView(row, rowParams)
        return row
    }

    /**
     * Single-row horizontally scrollable button rail used at large fontScale / narrow screens so
     * multi-button docks or sticky footers never overflow compact viewports vertically.
     */
    @JvmStatic
    fun addScrollableButtonRail(
        parent: LinearLayout,
        context: Context,
        minHeightDp: Int,
        fillViewport: Boolean,
        vararg buttons: Button?,
    ): HorizontalScrollView {
        val minHeightPx = maxOf(dp(context, minHeightDp), InterfaceSize.minTouchPx(context))
        val railScroll = HorizontalScrollView(context)
        railScroll.isHorizontalScrollBarEnabled = false
        railScroll.isFillViewport = fillViewport
        // The rail itself carries the touch-target floor, not only its
        // buttons, so a squeezed parent cannot measure it below minHeight.
        railScroll.minimumHeight = minHeightPx
        val rail = LinearLayout(context)
        rail.orientation = LinearLayout.HORIZONTAL
        for (i in buttons.indices) {
            prepareWrappingControl(buttons[i] ?: throw NullPointerException(), minHeightPx)
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            if (i > 0) lp.leftMargin = dp(context, 8)
            rail.addView(buttons[i] ?: throw NullPointerException(), lp)
        }
        railScroll.addView(
            rail,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        parent.addView(
            railScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        return railScroll
    }

    /** Full-width control with WRAP_CONTENT height and a minHeight floor. */
    @JvmStatic
    fun addFlexibleFullWidth(parent: LinearLayout, child: View, minHeightDp: Int) {
        val minHeightPx = maxOf(
            dp(parent.context, minHeightDp),
            InterfaceSize.minTouchPx(parent.context),
        )
        if (child is TextView) {
            prepareWrappingControl(child, minHeightPx)
        } else {
            child.minimumHeight = minHeightPx
        }
        val fullParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        fullParams.topMargin = dp(parent.context, 10)
        parent.addView(child, fullParams)
    }

    /**
     * True when a TextView's laid-out text fits inside its bounds (no vertical clip,
     * no ellipsis truncation). Call after layout.
     */
    @JvmStatic
    fun textFullyVisible(view: TextView?): Boolean {
        if (view == null || view.visibility != View.VISIBLE) return true
        val text = view.text
        if (text == null || text.isEmpty()) return true
        if (view.width <= 0 || view.height <= 0) return false
        val layout = view.layout ?: return false
        for (i in 0 until layout.lineCount) {
            if (layout.getEllipsisCount(i) > 0) return false
        }
        val textBottom = layout.getLineBottom(layout.lineCount - 1)
        val available = view.height - view.compoundPaddingTop - view.compoundPaddingBottom
        // 1px tolerance for density rounding.
        return textBottom <= available + 1
    }

    @JvmStatic
    fun textFullyVisible(view: View?): Boolean =
        view is TextView && textFullyVisible(view as TextView?)

    /** sp-sized text helper — never use dp for readable copy. */
    @JvmStatic
    fun setTextSizeSp(view: TextView, sp: Float) {
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
    }
}
