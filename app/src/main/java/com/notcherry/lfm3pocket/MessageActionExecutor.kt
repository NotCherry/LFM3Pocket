package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.AndroidActionExecutor.ActionResult

/** Adapter for draft_message and send_message tools. */
class MessageActionExecutor(controller: MessageActionController?) : AndroidActionExecutor {
    private val controller: MessageActionController =
        requireNotNull(controller) { "Missing message controller" }

    override fun execute(approvedToolName: String?, validatedArguments: Map<String, String>?): ActionResult =
        when {
            validatedArguments == null -> ActionResult(false, "INVALID_ARGUMENTS", "Missing arguments")
            approvedToolName == "draft_message" -> controller.draftMessage(
                validatedArguments["channel"],
                validatedArguments["to"],
                validatedArguments["body"],
                validatedArguments["package"],
            )
            approvedToolName == "send_message" -> controller.sendMessage(validatedArguments["draft_id"])
            else -> ActionResult(false, "UNKNOWN_TOOL", "This Android action is not enabled.")
        }
}
