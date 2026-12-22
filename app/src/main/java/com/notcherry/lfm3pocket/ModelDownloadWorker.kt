package com.notcherry.lfm3pocket

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.ForegroundInfo
import androidx.work.Worker
import androidx.work.WorkerParameters

/** Fallback background runner for model downloads below API 34 (foreground WorkManager work). */
class ModelDownloadWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val kind = parseKindOrNull(inputData.getString(KEY_KIND))
        val app = applicationContext
        val task = if (kind != null) ModelDownloadManager.taskFor(app, kind) else null
        return if (kind == null || task == null) Result.failure() else runForegroundDownload(app, kind, task)
    }

    private fun runForegroundDownload(
        app: Context,
        kind: ModelDownloadKind,
        task: ModelDownloadTask,
    ): Result {
        val cancel = ModelDownloadCancelToken()
        val title = app.getString(R.string.model_download_notification_title)
        ModelDownloadProgressRelay.setListener(kind) { k, label, percent ->
            if (k != null) {
                ModelDownloadNotifications.showProgress(app, k, title, label, percent)
            }
        }
        return try {
            val promotion = ModelDownloadForeground.promote {
                setForegroundAsync(
                    foregroundInfo(app, kind, app.getString(R.string.model_download_starting), -1),
                )
            }
            if (promotion == ModelDownloadOutcomes.ForegroundPromotion.FAILED) {
                ModelDownloadCoordinator.clearQueued(kind)
                task.notifyUiError(app.getString(R.string.model_download_foreground_failed))
                Result.failure()
            } else {
                val outcome = ModelDownloadCoordinator.run(task, cancel)
                ModelDownloadOutcomes.workManagerResult(outcome)
            }
        } finally {
            ModelDownloadProgressRelay.setListener(kind, null)
            ModelDownloadNotifications.dismiss(app, kind)
        }
    }

    override fun getForegroundInfo(): ForegroundInfo {
        val app = applicationContext
        val kind = parseKindOrNull(inputData.getString(KEY_KIND)) ?: ModelDownloadKind.CACTUS_WHISTLE
        return foregroundInfo(app, kind, app.getString(R.string.model_download_starting), -1)
    }

    override fun onStopped() {
        val kind = parseKindOrNull(inputData.getString(KEY_KIND))
        if (kind != null) {
            ModelDownloadCoordinator.requestSystemStop(kind)
        }
        super.onStopped()
    }

    companion object {
        const val KEY_KIND = "kind"

        @JvmStatic
        fun foregroundInfo(
            context: Context,
            kind: ModelDownloadKind,
            body: String?,
            percent: Int,
        ): ForegroundInfo =
            ForegroundInfo(
                kind.notificationId(),
                ModelDownloadNotifications.buildNotification(
                    context,
                    kind,
                    context.getString(R.string.model_download_notification_title),
                    body,
                    percent,
                ),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )

        private fun parseKindOrNull(raw: String?): ModelDownloadKind? =
            if (raw == null) {
                null
            } else {
                try {
                    ModelDownloadKind.valueOf(raw)
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
    }
}
