package com.notcherry.lfm3pocket

/** Validates a requested duration and reports only whether Android's clock app was opened. */
class TimerController(launcher: Launcher?) {
    fun interface Launcher {
        fun open(seconds: Int, label: String?)
    }

    class NoClockAppException : RuntimeException() {
        companion object {
            private const val serialVersionUID = 1L
        }
    }

    private val launcher: Launcher = requireNotNull(launcher) { "Missing timer launcher" }

    @Suppress("TooGenericExceptionCaught")
    fun request(seconds: Int, label: String?): AndroidActionExecutor.ActionResult {
        if (seconds < 1 || seconds > MAX_TIMER_SECONDS || !validLabel(label)) {
            return result(
                false,
                "INVALID_ARGUMENTS",
                "Timer duration must be 1..86400 seconds and label must be one line.",
            )
        }
        return try {
            launcher.open(seconds, label)
            val message = StringBuilder("About to open the Android clock to start a timer for ")
                .append(seconds)
                .append(" seconds")
            if (!label.isNullOrEmpty()) message.append(" labelled \"").append(label).append('"')
            message.append(
                ". Check the clock app to verify it started; this app cannot verify timer creation.",
            )
            result(true, "TIMER_REQUEST_OPENED", message.toString())
        } catch (_: NoClockAppException) {
            result(false, "CLOCK_APP_UNAVAILABLE", "No clock app can handle this timer request.")
        } catch (_: SecurityException) {
            result(
                false,
                "TIMER_REQUEST_DENIED",
                "Android denied opening the clock app for this timer request.",
            )
        } catch (_: RuntimeException) {
            result(false, "TIMER_REQUEST_FAILED", "Android could not open the timer request.")
        }
    }

    companion object {
        private const val MAX_TIMER_SECONDS = 86_400
        private const val MAX_LABEL_LENGTH = 100

        private fun validLabel(label: String?): Boolean {
            if (label == null || label.length > MAX_LABEL_LENGTH) return false
            return label.none { c -> Character.isISOControl(c) || c == '\u2028' || c == '\u2029' }
        }

        private fun result(
            success: Boolean,
            status: String,
            message: String,
        ): AndroidActionExecutor.ActionResult = AndroidActionExecutor.ActionResult(success, status, message)
    }
}
