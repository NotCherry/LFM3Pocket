package com.notcherry.lfm3pocket

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import androidx.annotation.RequiresApi
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * User-initiated data transfer job on API 34+ ([android.app.job.JobInfo.Builder.setUserInitiated]).
 */
class ModelDownloadJobService : JobService() {
    @Volatile
    private var activeJob: JobParameters? = null

    @Volatile
    private var activeKind: ModelDownloadKind? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        val kind = parseKindOrNull(params.extras.getString(ModelDownloadWorker.KEY_KIND))
        return if (kind == null) {
            jobFinished(params, false)
            false
        } else {
            startDownloadJob(kind, params)
            true
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun startDownloadJob(kind: ModelDownloadKind, params: JobParameters) {
        val title = getString(R.string.model_download_notification_title)
        val starting = getString(R.string.model_download_starting)
        setNotification(
            params,
            kind.notificationId(),
            ModelDownloadNotifications.buildNotification(this, kind, title, starting, -1),
            JOB_END_NOTIFICATION_POLICY_REMOVE,
        )
        activeJob = params
        activeKind = kind
        ModelDownloadProgressRelay.setListener(kind) { k, label, percent ->
            updateJobNotification(k, title, label, percent)
        }
        EXECUTOR.execute { runJob(kind, params) }
    }

    private fun updateJobNotification(kind: ModelDownloadKind?, title: String, label: String?, percent: Int) {
        if (Build.VERSION.SDK_INT < 34) return
        val params = activeJob
        if (params == null || kind != activeKind || kind == null) return
        setNotification(
            params,
            kind.notificationId(),
            ModelDownloadNotifications.buildNotification(this, kind, title, label, percent),
            JOB_END_NOTIFICATION_POLICY_REMOVE,
        )
    }

    private fun runJob(kind: ModelDownloadKind, params: JobParameters) {
        val task = ModelDownloadManager.taskFor(applicationContext, kind)
        if (task == null) {
            finishJob(params, ModelDownloadCoordinator.Result.FAILED)
            return
        }
        val cancel = ModelDownloadCancelToken()
        try {
            val outcome = ModelDownloadCoordinator.run(task, cancel)
            finishJob(params, outcome)
        } finally {
            ModelDownloadProgressRelay.setListener(kind, null)
            ModelDownloadNotifications.dismiss(applicationContext, kind)
            activeJob = null
            activeKind = null
        }
    }

    private fun finishJob(params: JobParameters, outcome: ModelDownloadCoordinator.Result) {
        jobFinished(params, ModelDownloadOutcomes.jobWantsReschedule(outcome))
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val kind = parseKindOrNull(params.extras.getString(ModelDownloadWorker.KEY_KIND)) ?: return false
        val stopReason = if (Build.VERSION.SDK_INT >= 34) {
            params.stopReason
        } else {
            JobParameters.STOP_REASON_UNDEFINED
        }
        val action = ModelDownloadJobStop.actionForStopReason(stopReason)
        if (action == ModelDownloadJobStop.Action.USER_CANCEL) {
            ModelDownloadCoordinator.requestUserCancel(kind)
        } else {
            ModelDownloadCoordinator.requestSystemStop(kind)
        }
        return ModelDownloadJobStop.onStopWantsReschedule(action)
    }

    companion object {
        const val JOB_ID_WHISTLE = 34_001
        const val JOB_ID_TINY_VOCA = 34_002
        const val JOB_ID_TSTT = 34_003
        const val JOB_ID_PARAKEET_V3 = 34_004
        const val JOB_ID_SPEAKER_DIARIZATION = 34_005
        const val JOB_ID_NEMOTRON_STREAMING_ASR = 34_006
        const val JOB_ID_NEMOTRON_STREAMING_DIAR = 34_007
        const val JOB_ID_RECOMMENDED_LFM3 = 34_008
        const val JOB_ID_MIRAGE = 34_009
        const val JOB_ID_DRAFT_MODEL = 34_010

        private val EXECUTOR: ExecutorService = Executors.newCachedThreadPool()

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
