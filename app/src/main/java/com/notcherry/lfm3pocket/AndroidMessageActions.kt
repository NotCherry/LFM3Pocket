package com.notcherry.lfm3pocket

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Opens SMS/share composer intents. No silent send; user completes in the target app. */
class AndroidMessageActions(context: Context?) {
    private val context: Context?

    init {
        var resolved = context
        if (context != null) {
            @Suppress("TooGenericExceptionCaught")
            try {
                val application = context.applicationContext
                if (application != null) resolved = application
            } catch (_: RuntimeException) {
                // keep null/default-deny behavior
            }
        }
        this.context = resolved
    }

    fun openSmsComposer(to: String?, body: String?) {
        val currentContext = checkNotNull(context) { "Android context is unavailable" }
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("smsto:${to ?: ""}")
            if (body != null) {
                putExtra("sms_body", body)
                putExtra(Intent.EXTRA_TEXT, body)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            currentContext.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            error("No SMS app available")
        }
    }

    fun openShareToPackage(packageName: String?, body: String?) {
        val currentContext = checkNotNull(context) { "Android context is unavailable" }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            if (body != null) putExtra(Intent.EXTRA_TEXT, body)
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            currentContext.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            error("Target app not available")
        }
    }
}
