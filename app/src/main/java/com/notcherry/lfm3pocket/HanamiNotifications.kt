package com.notcherry.lfm3pocket

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

/**
 * The only place that creates Hanami notification channels.
 *
 * Channel id `model_runtime` is shared with the foreground service.
 * The shade name is "Hanami model". A later approval channel should be named
 * "Hanami approval".
 */
object HanamiNotifications {
    const val MODEL_RUNTIME_CHANNEL_ID = "model_runtime"
    const val MODEL_DOWNLOAD_CHANNEL_ID = "model_download"
    const val REMINDER_CHANNEL_ID = "reminders"

    @JvmStatic
    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            MODEL_RUNTIME_CHANNEL_ID,
            context.getString(R.string.notification_channel_model_runtime),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.notification_channel_model_runtime_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)

        val downloads = NotificationChannel(
            MODEL_DOWNLOAD_CHANNEL_ID,
            context.getString(R.string.notification_channel_model_download),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.notification_channel_model_download_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(downloads)

        val reminders = NotificationChannel(
            REMINDER_CHANNEL_ID,
            context.getString(R.string.notification_channel_reminders),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.notification_channel_reminders_desc)
        }
        manager.createNotificationChannel(reminders)
    }
}
