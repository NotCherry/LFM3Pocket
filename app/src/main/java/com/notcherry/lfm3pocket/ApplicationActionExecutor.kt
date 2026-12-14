package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.AndroidActionExecutor.ActionResult

/** Strict adapter for the validated open_application request. */
class ApplicationActionExecutor(controller: InstalledAppController?) : AndroidActionExecutor {
    private val controller: InstalledAppController =
        requireNotNull(controller) { "Missing installed-app controller" }

    override fun execute(approvedToolName: String?, validatedArguments: Map<String, String>?): ActionResult =
        when {
            approvedToolName != "open_application" ->
                ActionResult(false, "UNKNOWN_TOOL", "This Android action is not enabled.")
            validatedArguments == null || validatedArguments.size != 1 || !validatedArguments.containsKey("package") ->
                ActionResult(false, "INVALID_ARGUMENTS", "Expected exactly one package argument.")
            else -> controller.open(validatedArguments["package"])
        }
}
