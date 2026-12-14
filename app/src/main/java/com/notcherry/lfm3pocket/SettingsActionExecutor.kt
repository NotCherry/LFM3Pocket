package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.AndroidActionExecutor.ActionResult

/** Strict adapter for the validated open_settings page. */
class SettingsActionExecutor(controller: SettingsPageController?) : AndroidActionExecutor {
    private val controller: SettingsPageController =
        requireNotNull(controller) { "Missing settings controller" }

    override fun execute(approvedToolName: String?, validatedArguments: Map<String, String>?): ActionResult =
        when {
            approvedToolName != "open_settings" ->
                ActionResult(false, "UNKNOWN_TOOL", "This Android action is not enabled.")
            validatedArguments == null || validatedArguments.size != 1 || !validatedArguments.containsKey("page") ->
                ActionResult(false, "INVALID_ARGUMENTS", "Expected exactly one supported settings page argument.")
            else -> controller.open(validatedArguments["page"])
        }
}
