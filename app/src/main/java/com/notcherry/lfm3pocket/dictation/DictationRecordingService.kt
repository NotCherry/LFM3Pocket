package com.notcherry.lfm3pocket.dictation

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.notcherry.lfm3pocket.ComposeHostActivity
import com.notcherry.lfm3pocket.HanamiNotifications
import com.notcherry.lfm3pocket.R

/**
 * Dedicated microphone foreground service for long-running (15–60 min) dictation
 * sessions so Android 9–16 continues delivering microphone audio while the screen is
 * locked or the app is backgrounded (ADR 0062).
 */
class DictationRecordingService : Service() {
    companion object {
        private const val NOTIFICATION_ID = 4102

        fun start(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, DictationRecordingService::class.java)
            try {
                ContextCompat.startForegroundService(appCtx, intent)
            } catch (_: Throwable) {
                // Foreground start may be refused in headless/test environments;
                // capture continues while app is foregrounded.
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            try {
                appCtx.stopService(Intent(appCtx, DictationRecordingService::class.java))
            } catch (_: Throwable) {
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        HanamiNotifications.ensureChannels(this)
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Throwable) {
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, ComposeHostActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, HanamiNotifications.MODEL_RUNTIME_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.dictation_fgs_title))
            .setContentText(getString(R.string.dictation_fgs_body))
            .setOngoing(true)
            .setContentIntent(pending)
            .build()
    }
}
