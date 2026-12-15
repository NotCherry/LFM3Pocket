package com.notcherry.lfm3pocket

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * App-level interface scale applied on top of the system font scale / density.
 *
 * Persisted as a multiplier from [MIN] (80%) to [MAX] (130%). Presets snap the
 * slider: Compact [COMPACT], Default [DEFAULT], Large [LARGE]. The density
 * is scaled so both typography (sp) and spacing (dp) shrink or grow together while the system
 * `fontScale` continues to apply on top.
 *
 * Every Activity must call [wrap] from `attachBaseContext` and
 * [recreateIfChanged] from `onResume` with the scale captured at
 * attach time, so back-stack screens pick up a Settings change.
 */
@Suppress("TooManyFunctions")
object InterfaceSize {
    const val MIN = 0.80f
    const val MAX = 1.30f
    const val COMPACT = 0.85f
    const val DEFAULT = 1.00f
    const val LARGE = 1.15f

    /** Accessibility minimum touch target in unscaled system dp. */
    const val MIN_TOUCH_DP = 48

    @JvmStatic
    fun clamp(scale: Float): Float {
        if (scale.isNaN() || scale.isInfinite()) return DEFAULT
        return maxOf(MIN, minOf(MAX, scale))
    }

    /** Snap a free slider value to the nearest named preset when within 0.02. */
    @JvmStatic
    fun nearestPreset(scale: Float): Float {
        val value = clamp(scale)
        var best = DEFAULT
        var bestDelta = abs(value - DEFAULT)
        for (preset in floatArrayOf(COMPACT, DEFAULT, LARGE)) {
            val delta = abs(value - preset)
            if (delta < bestDelta) {
                best = preset
                bestDelta = delta
            }
        }
        return if (bestDelta <= 0.02f) best else value
    }

    @JvmStatic
    fun isCompact(scale: Float): Boolean = abs(clamp(scale) - COMPACT) <= 0.02f

    @JvmStatic
    fun isDefault(scale: Float): Boolean = abs(clamp(scale) - DEFAULT) <= 0.02f

    @JvmStatic
    fun isLarge(scale: Float): Boolean = abs(clamp(scale) - LARGE) <= 0.02f

    @JvmStatic
    fun read(context: Context): Float = RuntimePreferences(context).interfaceScale()

    @JvmStatic
    fun write(context: Context, scale: Float) {
        RuntimePreferences(context).setInterfaceScale(scale)
    }

    /**
     * Wraps [base] so densityDpi is multiplied by the persisted interface scale.
     * System `fontScale` is left intact and therefore stacks on top.
     */
    @JvmStatic
    fun wrap(base: Context): Context {
        val scale = read(base)
        if (abs(scale - 1f) < 0.001f) return base
        val configuration = Configuration(base.resources.configuration)
        val dpi = (configuration.densityDpi * scale).roundToInt()
        configuration.densityDpi = maxOf(120, dpi)
        return base.createConfigurationContext(configuration)
    }

    /**
     * Recreates [activity] when the persisted interface scale differs from the scale that
     * was applied in `attachBaseContext`. Call from `onResume` so back-stack hosts
     * (Home, History, …) refresh after Settings changes the density.
     */
    @JvmStatic
    fun recreateIfChanged(activity: Activity?, attachedScale: Float) {
        if (activity == null) return
        val current = read(activity)
        if (abs(current - attachedScale) > 0.001f) activity.recreate()
    }

    /**
     * Pixel size of a [MIN_TOUCH_DP] target in *system* density, independent of the
     * interface scale. Use for View minWidth/minHeight so compact visuals keep a 48dp finger target.
     */
    @JvmStatic
    fun minTouchPx(@Suppress("UNUSED_PARAMETER") context: Context?): Int {
        // Prefer the real system density so unwrapped Application/Service contexts stay correct
        // even when prefs hold a non-1.0 scale (densityDpi rounding / floor 120 do not apply here).
        val systemDensity = Resources.getSystem().displayMetrics.density
        return (MIN_TOUCH_DP * systemDensity).roundToInt()
    }

    /** Percent label for the Settings slider (80–130). */
    @JvmStatic
    fun percent(scale: Float): Int = (clamp(scale) * 100f).roundToInt()

    @JvmStatic
    fun fromPercent(percent: Int): Float = clamp(percent / 100f)
}
