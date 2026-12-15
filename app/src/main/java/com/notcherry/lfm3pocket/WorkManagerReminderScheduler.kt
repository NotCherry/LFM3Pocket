package com.notcherry.lfm3pocket

import android.content.Context
import androidx.work.Data
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import java.util.function.LongSupplier

/** Schedules an inexact local reminder notification via WorkManager. */
class WorkManagerReminderScheduler(
    context: Context?,
    nowEpochSec: LongSupplier?,
) : ReminderScheduler {
    private val context: Context?
    private val nowEpochSec: LongSupplier

    constructor(context: Context?) : this(context, LongSupplier { System.currentTimeMillis() / MILLIS_PER_SECOND })

    init {
        var applicationContext: Context? = null
        @Suppress("TooGenericExceptionCaught")
        try {
            if (context != null) applicationContext = context.applicationContext
        } catch (_: RuntimeException) {
            // A contract test may construct an unattached Application.
        }
        this.context = applicationContext ?: context
        this.nowEpochSec = nowEpochSec ?: LongSupplier { System.currentTimeMillis() / MILLIS_PER_SECOND }
    }

    override fun schedule(whenEpochSec: Long, title: String?, body: String?): AndroidActionExecutor.ActionResult {
        val currentContext = context ?: return AndroidActionExecutor.ActionResult(
            false,
            "REMINDER_FAILED",
            "Android context is unavailable.",
        )
        val delaySec = whenEpochSec - nowEpochSec.asLong
        return if (delaySec <= 0) {
            AndroidActionExecutor.ActionResult(
                false,
                "INVALID_ARGUMENTS",
                "Reminder time must be in the future.",
            )
        } else {
            enqueueReminder(currentContext, whenEpochSec, delaySec, title, body)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun enqueueReminder(
        currentContext: Context,
        whenEpochSec: Long,
        delaySec: Long,
        title: String?,
        body: String?,
    ): AndroidActionExecutor.ActionResult =
        try {
            val safeTitle = title ?: ""
            val data = Data.Builder()
                .putLong(ReminderWorker.KEY_WHEN_EPOCH_SEC, whenEpochSec)
                .putString(ReminderWorker.KEY_TITLE, safeTitle)
                .putString(ReminderWorker.KEY_BODY, body ?: "")
                .build()
            val request = OneTimeWorkRequest.Builder(ReminderWorker::class.java)
                .setInitialDelay(delaySec, TimeUnit.SECONDS)
                .setInputData(data)
                .build()
            // Inexact WorkManager scheduling by default; no exact alarm permission requested.
            WorkManager.getInstance(currentContext).enqueue(request)
            AndroidActionExecutor.ActionResult(
                true,
                "REMINDER_SCHEDULED",
                "Reminder scheduled: \"$safeTitle\".",
            )
        } catch (_: Exception) {
            AndroidActionExecutor.ActionResult(false, "REMINDER_FAILED", "Could not schedule reminder.")
        }

    companion object {
        private const val MILLIS_PER_SECOND = 1_000L
    }
}
