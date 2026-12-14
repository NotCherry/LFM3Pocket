package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.AndroidActionExecutor.ActionResult

/** Strict adapter from the already-approved flashlight wire call to the Android camera boundary. */
class FlashlightActionExecutor(controller: FlashlightController?) : AndroidActionExecutor {
    private val controller: FlashlightController =
        requireNotNull(controller) { "Missing flashlight controller" }

    override fun execute(approvedToolName: String?, validatedArguments: Map<String, String>?): ActionResult =
        when {
            approvedToolName != "toggle_flashlight" ->
                ActionResult(false, "UNKNOWN_TOOL", "This Android action is not enabled.")
            validatedArguments == null || validatedArguments.size != 1 || !validatedArguments.containsKey("on") ->
                ActionResult(false, "INVALID_ARGUMENTS", "Expected exactly one boolean on argument.")
            else -> {
                val value = validatedArguments["on"]
                if (value != "true" && value != "false") {
                    ActionResult(false, "INVALID_ARGUMENTS", "The on argument must be true or false.")
                } else {
                    controller.setEnabled(value.toBoolean())
                }
            }
        }
}
