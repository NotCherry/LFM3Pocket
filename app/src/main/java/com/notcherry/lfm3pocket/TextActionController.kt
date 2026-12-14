package com.notcherry.lfm3pocket

/** Coordinates exact text copy/share actions after the app's approval policy has resolved. */
class TextActionController(clipboard: Clipboard?, shareSheet: ShareSheet?) {
    fun interface Clipboard {
        fun copy(text: String?)
    }

    fun interface ShareSheet {
        fun open(text: String?)
    }

    class NoShareSheetException : RuntimeException() {
        companion object {
            private const val serialVersionUID = 1L
        }
    }

    private val clipboard: Clipboard
    private val shareSheet: ShareSheet

    init {
        require(clipboard != null && shareSheet != null) { "Missing text action adapter" }
        this.clipboard = clipboard
        this.shareSheet = shareSheet
    }

    @Suppress("TooGenericExceptionCaught")
    fun copy(text: String?): AndroidActionExecutor.ActionResult {
        if (text == null || text.length > MAX_TEXT_LENGTH) {
            return result(
                false,
                "INVALID_ARGUMENTS",
                "Clipboard text must contain no more than 4000 characters.",
            )
        }
        return try {
            clipboard.copy(text)
            result(true, "TEXT_COPIED", "Copied the requested text to the clipboard.")
        } catch (_: RuntimeException) {
            result(false, "CLIPBOARD_FAILED", "Android could not copy the requested text.")
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun share(text: String?): AndroidActionExecutor.ActionResult {
        if (text.isNullOrEmpty() || text.length > MAX_TEXT_LENGTH) {
            return result(false, "INVALID_ARGUMENTS", "Share text must contain 1..4000 characters.")
        }
        return try {
            shareSheet.open(text)
            result(
                true,
                "SHARE_SHEET_OPENED",
                "Opened Android's share sheet. Choose where to share; nothing has been sent yet.",
            )
        } catch (_: NoShareSheetException) {
            result(
                false,
                "SHARE_SHEET_UNAVAILABLE",
                "Android has no app available to show the share sheet.",
            )
        } catch (_: RuntimeException) {
            result(false, "SHARE_SHEET_FAILED", "Android could not open the share sheet.")
        }
    }

    companion object {
        private const val MAX_TEXT_LENGTH = 4_000

        private fun result(
            success: Boolean,
            status: String,
            message: String,
        ): AndroidActionExecutor.ActionResult = AndroidActionExecutor.ActionResult(success, status, message)
    }
}
