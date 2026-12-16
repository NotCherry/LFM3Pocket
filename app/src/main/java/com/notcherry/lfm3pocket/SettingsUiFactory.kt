package com.notcherry.lfm3pocket

import android.app.Activity
import android.widget.Button
import android.widget.TextView

/** Narrow UI factory shared by settings sections and the chat shell (ADR 0024). */
interface SettingsUiFactory {
    fun settingsActivity(): Activity

    fun dp(n: Int): Int

    fun label(s: String?, sp: Int, color: Int): TextView

    fun button(title: String?): Button

    fun getString(resId: Int): String

    fun getString(resId: Int, vararg formatArgs: Any?): String

    fun getQuantityString(
        resId: Int,
        quantity: Int,
        vararg formatArgs: Any?,
    ): String = settingsActivity().resources.getQuantityString(resId, quantity, *formatArgs)
}
