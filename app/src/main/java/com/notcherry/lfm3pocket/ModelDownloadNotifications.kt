package com.notcherry.lfm3pocket

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/** Progress and cancel action for background model downloads. */
object ModelDownloadNotifications {
    const val ACTION_CANCEL = "com.notcherry.lfm3pocket.action.MODEL_DOWNLOAD_CANCEL"
    const val EXTRA_KIND = "kind"

    @JvmStatic
    fun build(
        context: Context,
        kind: ModelDownloadKind,
        title: String?,
        body: String?,
        percent: Int,
    ): NotificationCompat.Builder {
        HanamiNotifications.ensureChannels(context)
        val builder = NotificationCompat.Builder(
            context,
            HanamiNotifications.MODEL_DOWNLOAD_CHANNEL_ID,
        )
            .setSmallIcon(R.drawable.ic_stat_runtime)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(buildCancelAction(context, kind))
        if (percent >= 0) {
            builder.setProgress(PROGRESS_MAX, percent, false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder
    }

    @JvmStatic
    fun buildNotification(
        context: Context,
        kind: ModelDownloadKind,
        title: String?,
        body: String?,
        percent: Int,
    ): Notification = build(context, kind, title, body, percent).build()

    @JvmStatic
    fun showProgress(
        context: Context,
        kind: ModelDownloadKind,
        title: String?,
        body: String?,
        percent: Int,
    ) {
        try {
            NotificationManagerCompat.from(context).notify(
                kind.notificationId(),
                buildNotification(context, kind, title, body, percent),
            )
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS may be denied; download continues without shade progress.
        }
    }

    @JvmStatic
    fun dismiss(context: Context, kind: ModelDownloadKind) {
        NotificationManagerCompat.from(context).cancel(kind.notificationId())
    }

    @JvmStatic
    fun buildCancelAction(context: Context, kind: ModelDownloadKind): NotificationCompat.Action {
        val intent = Intent(context, ModelDownloadReceiver::class.java).apply {
            action = ACTION_CANCEL
            putExtra(EXTRA_KIND, kind.name)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pending = PendingIntent.getBroadcast(context, kind.ordinal, intent, flags)
        return NotificationCompat.Action(0, context.getString(R.string.model_download_cancel), pending)
    }

    private const val PROGRESS_MAX = 100
}
