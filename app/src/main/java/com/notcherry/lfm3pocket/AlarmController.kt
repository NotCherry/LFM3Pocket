package com.notcherry.lfm3pocket

import java.util.Locale

/** Validates a time and reports only whether Android's clock app was opened for the alarm request. */
class AlarmController(launcher: Launcher?) {
    interface Launcher {
        fun open(hour: Int, minute: Int, label: String?, days: List<Int>?)
        fun showAlarms()
    }

    class NoClockAppException : RuntimeException() {
        companion object {
            private const val serialVersionUID = 1L
        }
    }

    private val launcher: Launcher = launcher ?: throw IllegalArgumentException("Missing alarm launcher")

    fun request(hour: Int, minute: Int, label: String?): AndroidActionExecutor.ActionResult =
        request(hour, minute, label, emptyList())

    @Suppress("TooGenericExceptionCaught")
    fun request(
        hour: Int,
        minute: Int,
        label: String?,
        days: List<Int?>?,
    ): AndroidActionExecutor.ActionResult {
        val weekdays = normalizeDays(days)
        val validTime = hour in 0..23 && minute in 0..59
        if (!validTime || !validLabel(label) || weekdays == null) {
            return result(
                false,
                "INVALID_ARGUMENTS",
                "Alarm time must be 00:00..23:59, label must be one line, and days must be Calendar 1..7.",
            )
        }
        val safeLabel = label ?: ""
        return try {
            launcher.open(hour, minute, safeLabel, weekdays)
            val message = StringBuilder("About to open the Android clock to set an alarm for ")
                .append(String.format(Locale.ROOT, "%02d:%02d", hour, minute))
            if (safeLabel.isNotEmpty()) message.append(" labelled \"").append(safeLabel).append('"')
            if (weekdays.isNotEmpty()) message.append(" on days ").append(weekdays)
            message.append(". Check Clock to verify it was set; this app cannot verify alarm creation.")
            result(true, "ALARM_REQUEST_OPENED", message.toString())
        } catch (_: NoClockAppException) {
            result(false, "CLOCK_APP_UNAVAILABLE", "No clock app can handle this alarm request.")
        } catch (_: SecurityException) {
            result(false, "ALARM_REQUEST_DENIED", "Android denied opening the clock app for this alarm request.")
        } catch (_: RuntimeException) {
            result(false, "ALARM_REQUEST_FAILED", "Android could not open the alarm request.")
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun showAlarms(): AndroidActionExecutor.ActionResult =
        try {
            launcher.showAlarms()
            result(
                true,
                "SHOW_ALARMS_OPENED",
                "Opened the Android clock alarm list. Confirm what you see there; this app cannot read alarms.",
            )
        } catch (_: NoClockAppException) {
            result(false, "CLOCK_APP_UNAVAILABLE", "No clock app can show alarms.")
        } catch (_: SecurityException) {
            result(false, "ALARM_REQUEST_DENIED", "Android denied opening the clock app alarm list.")
        } catch (_: RuntimeException) {
            result(false, "ALARM_REQUEST_FAILED", "Android could not open the alarm list.")
        }

    companion object {
        private fun normalizeDays(days: List<Int?>?): List<Int>? {
            if (days == null) return emptyList()
            val copy = ArrayList<Int>()
            var valid = true
            for (day in days) {
                val outOfRange = day == null || day < 1 || day > 7
                if (outOfRange || copy.contains(day)) {
                    valid = false
                    break
                }
                copy.add(day)
            }
            return if (valid) copy else null
        }

        private fun validLabel(label: String?): Boolean {
            if (label == null || label.length > 100) return false
            return label.none { c -> Character.isISOControl(c) || c == '\u2028' || c == '\u2029' }
        }

        private fun result(success: Boolean, status: String, message: String): AndroidActionExecutor.ActionResult =
            AndroidActionExecutor.ActionResult(success, status, message)
    }
}
