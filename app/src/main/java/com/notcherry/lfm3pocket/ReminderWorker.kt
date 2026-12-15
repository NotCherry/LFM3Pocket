package com.notcherry.lfm3pocket

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Worker
import androidx.work.WorkerParameters
import kotlin.math.abs

/** Posts a scheduled reminder notification. Runs via WorkManager so it survives process death. */
class ReminderWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    @Suppress("TooGenericExceptionCaught")
    override fun doWork(): Result {
        val context = applicationContext
        HanamiNotifications.ensureChannels(context)
        val title = inputData.getString(KEY_TITLE) ?: ""
        val body = inputData.getString(KEY_BODY) ?: ""

        val builder = NotificationCompat.Builder(context, HanamiNotifications.REMINDER_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_runtime)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        return try {
            NotificationManagerCompat.from(context).notify(notificationId(), builder.build())
            Result.success()
        } catch (_: SecurityException) {
            // Notification permission may have been revoked after scheduling.
            Result.failure()
        } catch (_: RuntimeException) {
            Result.failure()
        }
    }

    private fun notificationId(): Int {
        val whenEpoch = inputData.getLong(KEY_WHEN_EPOCH_SEC, 0L)
        val title = inputData.getString(KEY_TITLE)
        val body = inputData.getString(KEY_BODY)
        var hash = 17
        hash = 31 * hash + (whenEpoch xor (whenEpoch ushr 32)).toInt()
        hash = 31 * hash + (title?.hashCode() ?: 0)
        hash = 31 * hash + (body?.hashCode() ?: 0)
        return if (hash == Int.MIN_VALUE || hash == 0) 1 else abs(hash)
    }

    companion object {
        const val KEY_WHEN_EPOCH_SEC = "when_epoch_sec"
        const val KEY_TITLE = "title"
        const val KEY_BODY = "body"
    }
}
