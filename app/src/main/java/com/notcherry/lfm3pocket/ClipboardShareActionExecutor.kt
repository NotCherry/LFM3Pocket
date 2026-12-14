package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.AndroidActionExecutor.ActionResult

/** Strict adapter for the copy_text and share_text requests. */
class ClipboardShareActionExecutor(controller: TextActionController?) : AndroidActionExecutor {
    private val controller: TextActionController =
        requireNotNull(controller) { "Missing text action controller" }

    override fun execute(approvedToolName: String?, validatedArguments: Map<String, String>?): ActionResult =
        when {
            approvedToolName != "copy_text" && approvedToolName != "share_text" ->
                ActionResult(false, "UNKNOWN_TOOL", "This Android action is not enabled.")
            validatedArguments == null || validatedArguments.size != 1 || !validatedArguments.containsKey("text") ->
                ActionResult(false, "INVALID_ARGUMENTS", "Expected exactly one text argument.")
            approvedToolName == "copy_text" -> controller.copy(validatedArguments["text"])
            else -> controller.share(validatedArguments["text"])
        }
}
