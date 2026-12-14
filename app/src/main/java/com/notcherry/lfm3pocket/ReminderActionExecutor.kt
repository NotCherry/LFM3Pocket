package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.AndroidActionExecutor.ActionResult

/** Strict adapter for the validated set_reminder arguments. */
class ReminderActionExecutor(scheduler: ReminderScheduler?) : AndroidActionExecutor {
    private val scheduler: ReminderScheduler =
        requireNotNull(scheduler) { "Missing reminder scheduler" }

    override fun execute(approvedToolName: String?, validatedArguments: Map<String, String>?): ActionResult =
        when {
            approvedToolName != "set_reminder" ->
                ActionResult(false, "UNKNOWN_TOOL", "This Android action is not enabled.")
            validatedArguments == null ||
                validatedArguments.size != 3 ||
                !validatedArguments.containsKey("when_epoch_sec") ||
                !validatedArguments.containsKey("title") ||
                !validatedArguments.containsKey("body") ->
                ActionResult(
                    false,
                    "INVALID_ARGUMENTS",
                    "Expected exactly when_epoch_sec, title, and body arguments.",
                )
            else -> executeValidated(
                validatedArguments["when_epoch_sec"],
                validatedArguments["title"],
                validatedArguments["body"],
            )
        }

    private fun executeValidated(whenRaw: String?, title: String?, body: String?): ActionResult =
        if (whenRaw == null || title == null || body == null) {
            ActionResult(false, "INVALID_ARGUMENTS", "Reminder arguments are invalid.")
        } else {
            try {
                scheduler.schedule(whenRaw.toLong(), title, body)
            } catch (_: NumberFormatException) {
                ActionResult(false, "INVALID_ARGUMENTS", "when_epoch_sec must be an integer epoch second.")
            }
        }
}
