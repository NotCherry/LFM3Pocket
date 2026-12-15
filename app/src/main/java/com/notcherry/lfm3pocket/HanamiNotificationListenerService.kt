package com.notcherry.lfm3pocket

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.text.TextUtils
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference

/**
 * Opt-in notification listener. Captures active notification snapshots only while system-bound.
 * Access is additionally gated by app-level master toggle and per-app allowlist at tool execution.
 */
class HanamiNotificationListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        refreshSnapshot()
    }

    override fun onListenerDisconnected() {
        connected = false
        SNAPSHOT.set(Collections.emptyList())
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        refreshSnapshot()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        refreshSnapshot()
    }

    private fun refreshSnapshot() {
        if (!connected) {
            SNAPSHOT.set(Collections.emptyList())
            return
        }
        val active: Array<StatusBarNotification>?
        try {
            active = activeNotifications
        } catch (e: RuntimeException) {
            SNAPSHOT.set(Collections.emptyList())
            return
        }
        if (active.isNullOrEmpty()) {
            SNAPSHOT.set(Collections.emptyList())
            return
        }
        val entries = ArrayList<NotificationAccess.Entry>(active.size)
        for (sbn in active) {
            if (sbn == null) continue
            val notification = sbn.notification
            val extras = notification?.extras
            val pkg = sbn.packageName
            var title = charSequence(extras, Notification.EXTRA_TITLE)
            if (title.isEmpty()) title = charSequence(extras, Notification.EXTRA_CONVERSATION_TITLE)
            var text = charSequence(extras, Notification.EXTRA_TEXT)
            if (text.isEmpty()) text = charSequence(extras, Notification.EXTRA_BIG_TEXT)
            if (text.isEmpty()) text = charSequence(extras, Notification.EXTRA_SUMMARY_TEXT)
            if (text.isEmpty()) text = charSequence(extras, Notification.EXTRA_SUB_TEXT)
            val lines = extras?.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            if (text.isEmpty() && !lines.isNullOrEmpty()) {
                val joined = StringBuilder()
                for (line in lines) {
                    if (line == null) continue
                    if (joined.isNotEmpty()) joined.append(" | ")
                    joined.append(line)
                }
                text = joined.toString()
            }
            entries.add(NotificationAccess.Entry(pkg, title, text))
        }
        SNAPSHOT.set(Collections.unmodifiableList(entries))
    }

    companion object {
        private val SNAPSHOT =
            AtomicReference<List<NotificationAccess.Entry>>(Collections.emptyList())

        @Volatile
        private var connected = false

        @JvmStatic
        fun isSystemEnabled(context: Context?): Boolean {
            if (context == null) return false
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners",
            )
            if (TextUtils.isEmpty(enabled)) return false
            val me = ComponentName(context, HanamiNotificationListenerService::class.java)
            val flat = me.flattenToString()
            val shortFlat = me.flattenToShortString()
            val parts = enabled.split(":")
            for (part in parts) {
                val value = part?.trim { it <= ' ' } ?: ""
                if (value.isEmpty()) continue
                if (value == flat || value == shortFlat) return true
                val component = ComponentName.unflattenFromString(value)
                if (component != null && component == me) return true
            }
            return false
        }

        /** Returns the latest snapshot, or null when the listener is not currently bound/available. */
        @JvmStatic
        fun snapshotOrNull(): List<NotificationAccess.Entry>? {
            if (!connected) return null
            return SNAPSHOT.get() ?: Collections.emptyList()
        }

        @JvmStatic
        fun clearForTest() {
            connected = false
            SNAPSHOT.set(Collections.emptyList())
        }

        private fun charSequence(extras: Bundle?, key: String?): String {
            if (extras == null || key == null) return ""
            val value = extras.getCharSequence(key)
            return value?.toString() ?: ""
        }
    }
}
