package com.notcherry.lfm3pocket

import android.app.Activity
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout

/**
 * Shared numeric stepper row builder used by [MainActivitySettingsHost.addSettingInput] (#322).
 */
object SettingStepperHelper {
    @JvmStatic
    @Suppress("LongParameterList")
    fun addSettingInput(
        ui: SettingsUiFactory,
        form: LinearLayout,
        title: String?,
        hint: String?,
        value: Int,
        id: Int,
        step: Int,
        min: Int,
        max: Int,
    ): EditText {
        val activity = ui.settingsActivity()
        val minTouch = maxOf(ui.dp(48), InterfaceSize.minTouchPx(activity))
        addHeaderLabels(ui, activity, form, title, hint)

        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val stepperWidth = maxOf(ui.dp(56), minTouch)
        val minus = createStepperButton(ui, "–", stepperWidth, minTouch)
        val field = createNumericField(activity, value, id, minTouch)
        val plus = createStepperButton(ui, "+", stepperWidth, minTouch)
        minus.setOnClickListener { nudge(field, -step, min, max) }
        plus.setOnClickListener { nudge(field, step, min, max) }

        row.addView(minus, LinearLayout.LayoutParams(stepperWidth, LinearLayout.LayoutParams.WRAP_CONTENT))
        val fieldParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = ui.dp(8)
            rightMargin = ui.dp(8)
        }
        row.addView(field, fieldParams)
        row.addView(plus, LinearLayout.LayoutParams(stepperWidth, LinearLayout.LayoutParams.WRAP_CONTENT))
        val rowParams = LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = ui.dp(4)
        }
        form.addView(row, rowParams)
        return field
    }

    @JvmStatic
    fun clampNudge(raw: String?, delta: Int, min: Int, max: Int): Int {
        val current = try {
            (raw?.trim { it <= ' ' } ?: "").toInt()
        } catch (_: NumberFormatException) {
            min
        }
        return maxOf(min, minOf(max, current + delta))
    }

    private fun addHeaderLabels(
        ui: SettingsUiFactory,
        activity: Activity,
        form: LinearLayout,
        title: String?,
        hint: String?,
    ) {
        val name = ui.label(title, 16, StillwaterUi.INK).apply {
            typeface = StillwaterUi.sansMedium(activity)
            setPadding(0, ui.dp(12), 0, ui.dp(2))
        }
        StillwaterReadable.prepareWrappingLabel(name)
        form.addView(name)

        val hintView = ui.label(hint, 13, StillwaterUi.SOFT).apply {
            typeface = StillwaterUi.sans(activity)
            setLineSpacing(0f, 1.25f)
            setPadding(0, 0, 0, ui.dp(8))
        }
        StillwaterReadable.prepareWrappingLabel(hintView)
        form.addView(hintView)
    }

    private fun createStepperButton(
        ui: SettingsUiFactory,
        symbol: String,
        stepperWidth: Int,
        minTouch: Int,
    ): Button {
        val button = ui.button(symbol)
        StillwaterUi.outlined(button)
        StillwaterReadable.setTextSizeSp(button, 20f)
        button.minWidth = stepperWidth
        button.minimumWidth = stepperWidth
        button.minimumHeight = minTouch
        StillwaterReadable.prepareWrappingControl(button, minTouch)
        return button
    }

    private fun createNumericField(
        activity: Activity,
        value: Int,
        id: Int,
        minTouch: Int,
    ): EditText {
        val field = EditText(activity)
        field.id = id
        field.isSingleLine = true
        field.inputType = InputType.TYPE_CLASS_NUMBER
        field.setText(value.toString())
        StillwaterReadable.setTextSizeSp(field, 16f)
        field.gravity = Gravity.CENTER
        field.typeface = StillwaterUi.mono(activity)
        StillwaterUi.styleBoxedInput(field)
        field.minimumHeight = minTouch
        return field
    }

    private fun nudge(field: EditText, delta: Int, min: Int, max: Int) {
        val next = clampNudge(field.text.toString(), delta, min, max)
        field.setText(next.toString())
    }
}
