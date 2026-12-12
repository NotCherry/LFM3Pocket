package com.notcherry.lfm3pocket.telemetry

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * WorkManager background sync worker that drains {@link TelemetryOutbox} to {@code ntfy.sh}
 * whenever network connectivity is available (ADR 0067).
 *
 * Kept explicitly in {@code app/proguard-rules.pro} for R8 release parity.
 */
class TelemetryUploadWorker(
    appContext: Context,
    params: WorkerParameters,
) : Worker(appContext, params) {

    override fun doWork(): Result {
        return try {
            val config = TelemetryConfigStore(applicationContext)
            val outbox = TelemetryOutbox(File(applicationContext.filesDir, TelemetryOutbox.DIR_NAME))
            val before = outbox.pendingCount()
            if (before == 0) return Result.success()
            val sent = outbox.drain(
                topic = config.activeTopic(),
                onResult = { ok, detail -> config.recordPushResult(ok, detail) },
            )
            val remaining = outbox.pendingCount()
            when {
                remaining == 0 -> Result.success()
                sent > 0 -> {
                    schedule(applicationContext)
                    Result.success()
                }
                else -> Result.retry()
            }
        } catch (_: Throwable) {
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "hanami_telemetry_ntfy_sync"

        @JvmStatic
        fun schedule(context: Context) {
            try {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = OneTimeWorkRequestBuilder<TelemetryUploadWorker>()
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, req)
            } catch (_: Throwable) {
                // WorkManager may be uninitialized in isolated unit tests; outbox stays on disk.
            }
        }
    }
}
