package com.notcherry.lfm3pocket

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock

/** Opens the platform clock UI with a timer request; it does not claim the timer was created. */
class AndroidClockTimer(context: Context?) : TimerController.Launcher {
    private val context: Context?

    init {
        var applicationContext: Context? = null
        @Suppress("TooGenericExceptionCaught")
        try {
            if (context != null) applicationContext = context.applicationContext
        } catch (_: RuntimeException) {
            // A contract test may construct an unattached Application.
        }
        this.context = applicationContext ?: context
    }

    override fun open(seconds: Int, label: String?) {
        val currentContext = checkNotNull(context) { "Android context is unavailable" }
        try {
            currentContext.startActivity(createIntent(seconds, label))
        } catch (_: ActivityNotFoundException) {
            throw TimerController.NoClockAppException()
        }
    }

    companion object {
        @JvmStatic
        fun createIntent(seconds: Int, label: String?): Intent =
            Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                .putExtra(AlarmClock.EXTRA_MESSAGE, label)
                // Leave UI visible so the user can verify or confirm the timer in the clock app.
                .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
