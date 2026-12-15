package com.notcherry.lfm3pocket

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Ongoing notification for the model runtime. Uses the platform template so the
 * shade picks text color. No custom RemoteViews, so a dark status bar cannot
 * end up with dark Stillwater ink on a dark notification.
 */
object RuntimeNotifications {
    const val CHANNEL_ID: String = HanamiNotifications.MODEL_RUNTIME_CHANNEL_ID
    const val NOTIFICATION_ID = 1001
    const val REMOTE_ASK_KEY = "hanami_remote_ask"
    private val CANDLE: Int = android.graphics.Color.rgb(230, 194, 122)

    @JvmStatic
    fun ensureChannel(context: Context) {
        HanamiNotifications.ensureChannels(context)
    }

    @JvmStatic
    fun build(
        context: Context,
        notice: RuntimeNotice,
        conversationId: String?,
        title: String?,
    ): Notification {
        ensureChannel(context)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        builder.setSmallIcon(R.drawable.ic_stat_runtime)
            .setContentTitle(notice.title)
            .setContentText(firstLine(notice.text))
            .setStyle(Notification.BigTextStyle().bigText(notice.text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setColor(CANDLE)
            .setColorized(false)
            .setCategory(
                if (notice.kind == RuntimeNotice.Kind.GENERATING) {
                    Notification.CATEGORY_PROGRESS
                } else {
                    Notification.CATEGORY_SERVICE
                },
            )
            .setVisibility(
                if (notice.publicLockScreen) {
                    Notification.VISIBILITY_PUBLIC
                } else {
                    Notification.VISIBILITY_PRIVATE
                },
            )
            .setContentIntent(openChat(context, conversationId, title))
            .setDeleteIntent(service(context, ModelRuntimeService.ACTION_UNLOAD, null, 1))
        if (notice.progressMax > 0) builder.setProgress(notice.progressMax, notice.progress, false)
        var code = 10
        for (action in notice.actions) {
            builder.addAction(actionOf(context, action, notice.proposalId, conversationId, title, code++))
        }
        return builder.build()
    }

    private fun actionOf(
        context: Context,
        action: RuntimeNotice.Action,
        proposalId: String?,
        conversationId: String?,
        title: String?,
        code: Int,
    ): Notification.Action = when (action) {
        RuntimeNotice.Action.STOP ->
            Notification.Action.Builder(
                null,
                context.getString(R.string.notification_action_stop),
                service(context, ModelRuntimeService.ACTION_STOP, null, code),
            ).build()
        RuntimeNotice.Action.UNLOAD ->
            Notification.Action.Builder(
                null,
                context.getString(R.string.notification_action_unload),
                service(context, ModelRuntimeService.ACTION_UNLOAD, null, code),
            ).build()
        RuntimeNotice.Action.OPEN ->
            Notification.Action.Builder(
                null,
                context.getString(R.string.notification_action_open),
                openChat(context, conversationId, title),
            ).build()
        RuntimeNotice.Action.ASK -> askAction(context, code)
        RuntimeNotice.Action.TALK ->
            Notification.Action.Builder(
                null,
                context.getString(R.string.notification_action_talk),
                service(context, ModelRuntimeService.ACTION_TALK, null, code),
            ).build()
        RuntimeNotice.Action.REVIEW ->
            Notification.Action.Builder(
                null,
                context.getString(R.string.notification_action_review),
                review(context, proposalId, code),
            ).build()
        RuntimeNotice.Action.APPROVE ->
            Notification.Action.Builder(
                null,
                context.getString(R.string.notification_action_approve),
                service(context, ModelRuntimeService.ACTION_APPROVE, proposalId, code),
            ).build()
        RuntimeNotice.Action.REJECT ->
            Notification.Action.Builder(
                null,
                context.getString(R.string.notification_action_reject),
                service(context, ModelRuntimeService.ACTION_REJECT, proposalId, code),
            ).build()
    }

    private fun openChat(context: Context, conversationId: String?, title: String?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_HISTORY_CONVERSATION_ID, conversationId ?: "")
            .putExtra(MainActivity.EXTRA_HISTORY_TITLE, title ?: "")
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
            )
        return PendingIntent.getActivity(
            context,
            2,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun review(context: Context, proposalId: String?, code: Int): PendingIntent {
        val intent = Intent(context, ToolConfirmationActivity::class.java)
            .putExtra("proposal_id", proposalId ?: "")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(
            context,
            code,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun askAction(context: Context, code: Int): Notification.Action {
        val input = RemoteInput.Builder(REMOTE_ASK_KEY)
            .setLabel(context.getString(R.string.notification_ask_label))
            .build()
        val intent = Intent(context, ModelRuntimeService::class.java)
            .setAction(ModelRuntimeService.ACTION_ASK)
        val pending = PendingIntent.getService(
            context,
            code,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        return Notification.Action.Builder(
            null,
            context.getString(R.string.notification_action_ask),
            pending,
        ).addRemoteInput(input).build()
    }

    private fun service(
        context: Context,
        action: String,
        proposalId: String?,
        code: Int,
    ): PendingIntent {
        val intent = Intent(context, ModelRuntimeService::class.java).setAction(action)
        if (proposalId != null) intent.putExtra(ModelRuntimeService.EXTRA_PROPOSAL_ID, proposalId)
        return PendingIntent.getService(
            context,
            code,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun firstLine(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        val nl = text.indexOf('\n')
        return if (nl < 0) text else text.substring(0, nl)
    }

    /** One-shot alert when a reply finishes while no activity is visible. */
    @JvmStatic
    fun notifyReplyReady(
        context: Context,
        conversationId: String?,
        title: String?,
        status: String?,
    ) {
        ensureChannel(context)
        val body = if (status.isNullOrBlank()) {
            context.getString(R.string.notification_reply_ready_text)
        } else {
            status
        }
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        builder.setSmallIcon(R.drawable.ic_stat_runtime)
            .setContentTitle(context.getString(R.string.notification_reply_ready_title))
            .setContentText(firstLine(body))
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setColor(CANDLE)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(openChat(context, conversationId, title))
        context.getSystemService(NotificationManager::class.java)
            ?.notify(NOTIFICATION_ID + 1, builder.build())
    }
}
