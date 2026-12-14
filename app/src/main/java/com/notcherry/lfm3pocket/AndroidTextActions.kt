package com.notcherry.lfm3pocket

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent

/** Android clipboard and chooser adapters. Sharing opens UI and never sends on the user's behalf. */
class AndroidTextActions(context: Context?) :
    TextActionController.Clipboard,
    TextActionController.ShareSheet {
    private val context: Context?

    init {
        var resolved = context
        if (context != null) {
            @Suppress("TooGenericExceptionCaught")
            try {
                val application = context.applicationContext
                if (application != null) resolved = application
            } catch (_: RuntimeException) {
                // Preserve default-deny behavior in unattached dependency contract tests.
            }
        }
        this.context = resolved
    }

    override fun copy(text: String?) {
        val currentContext = checkNotNull(context) { "Android context is unavailable" }
        val clipboard = checkNotNull(
            currentContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager,
        ) { "Android clipboard is unavailable" }
        clipboard.setPrimaryClip(ClipData.newPlainText("Hanami", text))
    }

    override fun open(text: String?) {
        val currentContext = checkNotNull(context) { "Android context is unavailable" }
        try {
            currentContext.startActivity(createChooserIntent(text))
        } catch (_: ActivityNotFoundException) {
            throw TextActionController.NoShareSheetException()
        }
    }

    companion object {
        @JvmStatic
        fun createChooserIntent(text: String?): Intent {
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text)
            return Intent.createChooser(send, "Share text")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
