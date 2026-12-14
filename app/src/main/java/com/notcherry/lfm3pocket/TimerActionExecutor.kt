package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.AndroidActionExecutor.ActionResult

/** Strict adapter for the validated set_timer arguments. */
class TimerActionExecutor(controller: TimerController?) : AndroidActionExecutor {
    private val controller: TimerController =
        requireNotNull(controller) { "Missing timer controller" }

    override fun execute(approvedToolName: String?, validatedArguments: Map<String, String>?): ActionResult =
        when {
            approvedToolName != "set_timer" ->
                ActionResult(false, "UNKNOWN_TOOL", "This Android action is not enabled.")
            validatedArguments == null ||
                validatedArguments.size != 2 ||
                !validatedArguments.containsKey("seconds") ||
                !validatedArguments.containsKey("label") ->
                ActionResult(false, "INVALID_ARGUMENTS", "Expected exactly seconds and label arguments.")
            else -> executeValidated(validatedArguments["seconds"], validatedArguments["label"])
        }

    private fun executeValidated(seconds: String?, label: String?): ActionResult =
        if (seconds == null || !DURATION_REGEX.matches(seconds) || label == null) {
            ActionResult(false, "INVALID_ARGUMENTS", "Timer duration or label is invalid.")
        } else {
            try {
                controller.request(seconds.toInt(), label)
            } catch (_: NumberFormatException) {
                ActionResult(false, "INVALID_ARGUMENTS", "Timer duration must be 1..86400 seconds.")
            }
        }

    companion object {
        private val DURATION_REGEX = Regex("[0-9]{1,5}")
    }
}
