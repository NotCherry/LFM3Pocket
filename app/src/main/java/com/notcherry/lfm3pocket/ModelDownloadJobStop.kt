package com.notcherry.lfm3pocket

import android.app.job.JobParameters

/** Distinguishes user cancel from system job stop (constraints, health, task manager). */
object ModelDownloadJobStop {
    enum class Action {
        USER_CANCEL,
        SYSTEM_STOP,
    }

    @JvmStatic
    fun actionForStopReason(stopReason: Int): Action =
        if (stopReason == JobParameters.STOP_REASON_CANCELLED_BY_APP ||
            stopReason == JobParameters.STOP_REASON_USER
        ) {
            Action.USER_CANCEL
        } else {
            Action.SYSTEM_STOP
        }

    @JvmStatic
    fun onStopWantsReschedule(action: Action?): Boolean = action == Action.SYSTEM_STOP
}
