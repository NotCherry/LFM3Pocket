package com.notcherry.lfm3pocket

import android.content.res.ColorStateList
import android.os.Handler
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs

/**
 * Settings scroll section for interface scale: presets, slider, and density recreate.
 * Owns view wiring and paint logic; [MainActivity] keeps lifecycle and activity results.
 */
internal class AppearanceSettingsSection(private val host: MainActivitySettingsHost) {
    private val mainHandler: Handler = host.settingsMainHandler()
    private var interfaceCompactButton: Button? = null
    private var interfaceDefaultButton: Button? = null
    private var interfaceLargeButton: Button? = null
    private var interfaceSizeSlider: SeekBar? = null
    private var interfaceSizeValue: TextView? = null
    private var bindingInterfaceSize = false
    private var interfaceSliderTracking = false
    private var pendingInterfaceSliderScale = InterfaceSize.DEFAULT
    private val applyInterfaceSlider = Runnable {
        if (host.isHostFinishing() || bindingInterfaceSize || interfaceSliderTracking) {
            return@Runnable
        }
        applyInterfaceSize(pendingInterfaceSliderScale)
    }

    fun mount(configuration: LinearLayout, ink: Int, inkMuted: Int) {
        val section = StillwaterSettingsLedger.flatSection(
            configuration,
            host.getString(R.string.appearance_heading),
        )
        section.id = R.id.settings_appearance
        val title = host.label(host.getString(R.string.interface_size_label), 16, ink)
        title.typeface = StillwaterUi.sansMedium(host.settingsActivity())
        StillwaterReadable.prepareWrappingLabel(title)
        section.addView(title)
        StillwaterUi.settingsHelp(section, host.getString(R.string.interface_size_help))

        interfaceCompactButton = interfacePreset(
            host.getString(R.string.interface_size_compact),
            InterfaceSize.COMPACT,
            R.id.settings_interface_compact,
        )
        interfaceDefaultButton = interfacePreset(
            host.getString(R.string.interface_size_default),
            InterfaceSize.DEFAULT,
            R.id.settings_interface_default,
        )
        interfaceLargeButton = interfacePreset(
            host.getString(R.string.interface_size_large),
            InterfaceSize.LARGE,
            R.id.settings_interface_large,
        )
        val presets = StillwaterReadable.addFlexibleButtonRow(
            section,
            host.settingsActivity(),
            48,
            interfaceCompactButton,
            interfaceDefaultButton,
            interfaceLargeButton,
        )
        presets.id = R.id.settings_interface_size

        val value = host.label("", 14, StillwaterUi.CANDLE)
        interfaceSizeValue = value
        value.id = R.id.settings_interface_value
        value.typeface = StillwaterUi.mono(host.settingsActivity())
        StillwaterReadable.prepareWrappingLabel(value)
        value.setPadding(0, host.dp(12), 0, host.dp(4))
        section.addView(value)

        val slider = SeekBar(host.settingsActivity())
        interfaceSizeSlider = slider
        slider.id = R.id.settings_interface_slider
        // Prevent Activity.onRestoreInstanceState from overwriting the new preset after recreate().
        slider.isSaveEnabled = false
        slider.max = 50 // 80..130 in 1% steps
        slider.thumbTintList = ColorStateList.valueOf(StillwaterUi.CANDLE)
        slider.progressTintList = ColorStateList.valueOf(StillwaterUi.CANDLE)
        slider.progressBackgroundTintList = ColorStateList.valueOf(StillwaterUi.LINE)
        slider.minimumHeight = InterfaceSize.minTouchPx(host.settingsActivity())
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                val scale = InterfaceSize.fromPercent(80 + progress)
                interfaceSizeValue?.text = host.getString(
                    R.string.interface_size_percent,
                    InterfaceSize.percent(scale),
                )
                if (!fromUser || bindingInterfaceSize) return
                highlightInterfaceSize(scale)
                // TalkBack / D-pad change progress without start/stop tracking. Debounce those
                // writes so finger drags still apply only on stop.
                if (!interfaceSliderTracking) {
                    pendingInterfaceSliderScale = scale
                    mainHandler.removeCallbacks(applyInterfaceSlider)
                    mainHandler.postDelayed(applyInterfaceSlider, 350)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                interfaceSliderTracking = true
                mainHandler.removeCallbacks(applyInterfaceSlider)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                interfaceSliderTracking = false
                if (bindingInterfaceSize) return
                applyInterfaceSize(InterfaceSize.fromPercent(80 + seekBar.progress))
            }
        })
        section.addView(
            slider,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        syncControls()
    }

    private fun interfacePreset(title: String, scale: Float, id: Int): Button {
        val presetButton = host.button(title)
        presetButton.id = id
        StillwaterUi.outlined(presetButton)
        presetButton.setOnClickListener {
            if (bindingInterfaceSize) return@setOnClickListener
            applyInterfaceSize(scale)
        }
        return presetButton
    }

    private fun applyInterfaceSize(scale: Float) {
        val next = InterfaceSize.clamp(scale)
        if (abs(next - InterfaceSize.read(host.settingsActivity())) < 0.001f) {
            syncControls()
            return
        }
        InterfaceSize.write(host.settingsActivity(), next)
        host.prepareSettingsRecreateForInterfaceSize()
    }

    fun syncControls() {
        val slider = interfaceSizeSlider ?: return
        bindingInterfaceSize = true
        val scale = InterfaceSize.read(host.settingsActivity())
        slider.progress = InterfaceSize.percent(scale) - 80
        interfaceSizeValue?.text = host.getString(
            R.string.interface_size_percent,
            InterfaceSize.percent(scale),
        )
        highlightInterfaceSize(scale)
        bindingInterfaceSize = false
    }

    fun dispose() {
        mainHandler.removeCallbacks(applyInterfaceSlider)
    }

    private fun highlightInterfaceSize(scale: Float) {
        StillwaterUi.segmented(interfaceCompactButton, InterfaceSize.isCompact(scale))
        StillwaterUi.segmented(interfaceDefaultButton, InterfaceSize.isDefault(scale))
        StillwaterUi.segmented(interfaceLargeButton, InterfaceSize.isLarge(scale))
    }
}
