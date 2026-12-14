package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.AndroidActionExecutor.ActionResult

/** Strict adapter from an approved set_volume call to the checked volume controller. */
class VolumeActionExecutor(controller: VolumeController?) : AndroidActionExecutor {
    private val controller: VolumeController =
        requireNotNull(controller) { "Missing volume controller" }

    override fun execute(approvedToolName: String?, validatedArguments: Map<String, String>?): ActionResult =
        when {
            approvedToolName != "set_volume" ->
                ActionResult(false, "UNKNOWN_TOOL", "This Android action is not enabled.")
            validatedArguments == null ||
                validatedArguments.size != 2 ||
                !validatedArguments.containsKey("stream") ||
                !validatedArguments.containsKey("percent") ->
                ActionResult(false, "INVALID_ARGUMENTS", "Expected exactly stream and percent arguments.")
            else -> executeValidated(validatedArguments["stream"], validatedArguments["percent"])
        }

    private fun executeValidated(stream: String?, percent: String?): ActionResult =
        if (percent == null || !PERCENT_REGEX.matches(percent)) {
            ActionResult(false, "INVALID_ARGUMENTS", "Volume percent must be an integer from 0 to 100.")
        } else {
            try {
                controller.setVolume(stream, percent.toInt())
            } catch (_: NumberFormatException) {
                ActionResult(false, "INVALID_ARGUMENTS", "Volume percent must be an integer from 0 to 100.")
            }
        }

    companion object {
        private val PERCENT_REGEX = Regex("[0-9]{1,3}")
    }
}
