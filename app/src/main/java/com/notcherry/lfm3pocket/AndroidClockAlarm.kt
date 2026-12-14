package com.notcherry.lfm3pocket

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock

/** Requests a persistent alarm through Android's clock UI after app-level confirmation. */
class AndroidClockAlarm(context: Context?) : AlarmController.Launcher {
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

    override fun open(hour: Int, minute: Int, label: String?, days: List<Int>?) {
        val currentContext = checkNotNull(context) { "Android context is unavailable" }
        try {
            currentContext.startActivity(createIntent(hour, minute, label, days))
        } catch (_: ActivityNotFoundException) {
            throw AlarmController.NoClockAppException()
        }
    }

    override fun showAlarms() {
        val currentContext = checkNotNull(context) { "Android context is unavailable" }
        try {
            currentContext.startActivity(createShowIntent())
        } catch (_: ActivityNotFoundException) {
            throw AlarmController.NoClockAppException()
        }
    }

    companion object {
        @JvmStatic
        fun createIntent(hour: Int, minute: Int, label: String?, days: List<Int>?): Intent {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, hour)
                .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                .putExtra(AlarmClock.EXTRA_MESSAGE, label)
                // The clock can display its UI; the app-level consent was already required.
                .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!days.isNullOrEmpty()) {
                intent.putExtra(AlarmClock.EXTRA_DAYS, ArrayList(days))
            }
            return intent
        }

        @JvmStatic
        fun createShowIntent(): Intent =
            Intent(AlarmClock.ACTION_SHOW_ALARMS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
