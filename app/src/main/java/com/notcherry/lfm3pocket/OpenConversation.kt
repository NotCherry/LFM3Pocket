package com.notcherry.lfm3pocket

/** Which conversation a chat screen opens, and whether a running reply must be confirmed first. */
class OpenConversation private constructor(
    @JvmField val id: String?,
    @JvmField val confirmSwitch: Boolean,
) {
    companion object {
        /**
         * Preference and explicit extras win over the resident id so a stored conversation
         * (history, a notification, or a test seed) is the one that receives new rows.
         * The resident id is only a fallback before anything has been stored.
         * Switching away from a reply that is still generating must be confirmed.
         */
        @JvmStatic
        fun choose(
            intentId: String?,
            preferenceId: String?,
            runtimeId: String?,
            generating: Boolean,
            minted: String?,
        ): OpenConversation {
            val id = when {
                !blank(intentId) -> intentId
                !blank(preferenceId) -> preferenceId
                !blank(runtimeId) -> runtimeId
                else -> minted
            }
            val switching = !blank(runtimeId) && runtimeId != id
            return OpenConversation(id, switching && generating)
        }

        private fun blank(value: String?): Boolean = value == null || value.isBlank()
    }
}
