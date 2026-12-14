package com.notcherry.lfm3pocket

import androidx.work.ListenableWorker

/** Pure mapping from coordinator results to JobScheduler / WorkManager completion. */
object ModelDownloadOutcomes {
    enum class ForegroundPromotion {
        OK,
        FAILED,
    }

    /** Second argument to [android.app.job.JobService.jobFinished]. */
    @JvmStatic
    fun jobWantsReschedule(outcome: ModelDownloadCoordinator.Result?): Boolean =
        outcome == ModelDownloadCoordinator.Result.STOPPED

    @JvmStatic
    fun workManagerResult(outcome: ModelDownloadCoordinator.Result): ListenableWorker.Result =
        when (outcome) {
            ModelDownloadCoordinator.Result.SUCCESS -> ListenableWorker.Result.success()
            ModelDownloadCoordinator.Result.STOPPED -> ListenableWorker.Result.retry()
            ModelDownloadCoordinator.Result.CANCELLED,
            ModelDownloadCoordinator.Result.FAILED,
            ModelDownloadCoordinator.Result.ALREADY_RUNNING,
            -> ListenableWorker.Result.failure()
        }

    @JvmStatic
    fun foregroundPromotion(promoted: Boolean): ForegroundPromotion =
        if (promoted) ForegroundPromotion.OK else ForegroundPromotion.FAILED
}
