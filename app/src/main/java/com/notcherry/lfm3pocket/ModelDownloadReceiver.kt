package com.notcherry.lfm3pocket

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Handles notification Cancel for in-flight model downloads. */
class ModelDownloadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null || ModelDownloadNotifications.ACTION_CANCEL != intent.action) return
        val raw = intent.getStringExtra(ModelDownloadNotifications.EXTRA_KIND) ?: return
        try {
            val kind = ModelDownloadKind.valueOf(raw)
            ModelDownloadManager.getInstance(context).cancel(kind)
        } catch (_: IllegalArgumentException) {
            // Unknown kind from an old notification after an app upgrade.
        }
    }
}
