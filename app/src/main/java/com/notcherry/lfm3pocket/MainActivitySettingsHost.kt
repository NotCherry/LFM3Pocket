package com.notcherry.lfm3pocket

import android.os.Handler
import android.widget.EditText
import android.widget.LinearLayout

/**
 * Settings-scroll hooks the section controllers need from [MainActivity],
 * without taking a hard reference to the activity class. Extends [SettingsUiFactory]
 * for shared label/button/dp helpers; chat status is not on this contract (see
 * [ChatShellSection] and ADR 0024 amended in #292).
 */
interface MainActivitySettingsHost : SettingsUiFactory {
    fun isHostFinishing(): Boolean

    fun settingsMainHandler(): Handler

    fun prepareSettingsRecreateForInterfaceSize()

    /** Recreates the host with Settings reopened (language change). */
    fun prepareSettingsRecreate() {
        prepareSettingsRecreateForInterfaceSize()
    }

    @Suppress("LongParameterList") // Preserves existing Java interface signature during Stage 1 mechanical conversion.
    fun addSettingInput(
        form: LinearLayout?,
        title: String?,
        hint: String?,
        value: Int,
        id: Int,
        step: Int,
        min: Int,
        max: Int,
    ): EditText
}
