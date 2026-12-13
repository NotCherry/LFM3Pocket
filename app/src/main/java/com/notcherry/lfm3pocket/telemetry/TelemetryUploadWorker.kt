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
 * WorkManager sync worker for opt-in telemetry relay delivery (ADR 0069).
 *
 * - Immediately exits with {@link Result#success()} if opt-in telemetry is disabled or no HTTPS
 *   relay URL is configured.
 * - Drains in a bounded loop inside {@code doWork()} (never self-schedules with KEEP while running).
 * - Kept explicitly in {@code app/proguard-rules.pro} for R8 release parity.
 */
class TelemetryUploadWorker(
    appContext: Context,
    params: WorkerParameters,
) : Worker(appContext, params) {

    override fun doWork(): Result {
        return try {
            val config = TelemetryConfigStore(applicationContext)
            val relayUrl = config.activeRelayUrl()
            if (!config.isOptInEnabled() || relayUrl.isBlank()) {
                return Result.success()
            }
            val outbox = TelemetryOutbox(File(applicationContext.filesDir, TelemetryOutbox.DIR_NAME))
            for (batch in 0 until MAX_BATCHES_PER_RUN) {
                if (outbox.pendingCount() == 0) return Result.success()
                val outcome = outbox.drain(
                    relayUrl = relayUrl,
                    maxBatch = BATCH_SIZE,
                    onResult = { ok, detail -> config.recordPushResult(ok, detail) },
                )
                if (outcome.transientFailure) {
                    if (outcome.retryAfterSeconds > 0L) {
                        scheduleDelayed(applicationContext, outcome.retryAfterSeconds)
                        return Result.success()
                    }
                    return Result.retry()
                }
                if (outcome.sentCount == 0 && outcome.evictedPoisonCount == 0) {
                    break
                }
            }
            if (outbox.pendingCount() > 0) Result.retry() else Result.success()
        } catch (_: Throwable) {
            Result.retry()
        }
    }

    companion object {
        internal const val UNIQUE_WORK_NAME = "hanami_optin_telemetry_sync"
        private const val MAX_BATCHES_PER_RUN = 5
        private const val BATCH_SIZE = 10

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
                    .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
            } catch (_: Throwable) {}
        }

        @JvmStatic
        fun scheduleDelayed(context: Context, delaySeconds: Long) {
            try {
                val boundedDelay = delaySeconds.coerceIn(5L, 3600L)
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = OneTimeWorkRequestBuilder<TelemetryUploadWorker>()
                    .setConstraints(constraints)
                    .setInitialDelay(boundedDelay, TimeUnit.SECONDS)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, req)
            } catch (_: Throwable) {}
        }

        @JvmStatic
        fun cancel(context: Context) {
            try {
                WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
            } catch (_: Throwable) {}
        }
    }
}
