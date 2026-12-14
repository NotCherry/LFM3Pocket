package com.notcherry.lfm3pocket

/**
 * Boundary for future validated Android actions.
 * Model-generated strings must be validated and authorized before execution.
 */
fun interface AndroidActionExecutor {
    fun execute(approvedToolName: String?, validatedArguments: Map<String, String>?): ActionResult

    class ActionResult(
        @JvmField val succeeded: Boolean,
        @JvmField val status: String?,
        @JvmField val message: String?,
    )
}
