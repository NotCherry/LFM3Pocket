package com.notcherry.lfm3pocket

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.PersistableBundle
import android.os.StatFs
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager

/** Schedules model downloads outside the Activity and survives backgrounding. */
@Suppress("TooManyFunctions", "TooGenericExceptionCaught", "SwallowedException", "ReturnCount")
class ModelDownloadManager(
    context: Context,
    private val usableSpace: ModelDownloadPolicies.UsableSpace,
    private val meteredNetwork: ModelDownloadPolicies.MeteredNetwork,
) {
    enum class StartResult {
        STARTED,
        ALREADY_RUNNING,
        INSUFFICIENT_SPACE,
        METERED_NEEDS_CONFIRMATION,
        SCHEDULE_FAILED,
    }

    private val appContext: Context = context.applicationContext

    private constructor(context: Context) : this(
        context,
        ModelDownloadPolicies.UsableSpace { path ->
            try {
                StatFs(path).availableBytes
            } catch (e: RuntimeException) {
                0L
            }
        },
        ModelDownloadPolicies.MeteredNetwork {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            cm != null && cm.isActiveNetworkMetered
        },
    )

    fun isDownloading(kind: ModelDownloadKind): Boolean =
        ModelDownloadCoordinator.isActiveOrQueued(kind)

    fun startWhistle(meteredConfirmed: Boolean): StartResult =
        start(ModelDownloadKind.CACTUS_WHISTLE, meteredConfirmed)

    fun startTinyVoca(meteredConfirmed: Boolean): StartResult =
        start(ModelDownloadKind.TINY_VOCA, meteredConfirmed)

    fun startTstt(meteredConfirmed: Boolean): StartResult =
        start(ModelDownloadKind.TSTT, meteredConfirmed)

    fun startParakeetV3(meteredConfirmed: Boolean): StartResult =
        start(ModelDownloadKind.PARAKEET_V3, meteredConfirmed)

    fun startSpeakerDiarization(meteredConfirmed: Boolean): StartResult =
        start(ModelDownloadKind.SPEAKER_DIARIZATION, meteredConfirmed)

    fun startNemotronStreamingAsr(meteredConfirmed: Boolean): StartResult =
        start(ModelDownloadKind.NEMOTRON_STREAMING_ASR, meteredConfirmed)

    fun startNemotronStreamingDiar(meteredConfirmed: Boolean): StartResult =
        start(ModelDownloadKind.NEMOTRON_STREAMING_DIAR, meteredConfirmed)

    fun startRecommendedLfm3(meteredConfirmed: Boolean): StartResult =
        start(ModelDownloadKind.RECOMMENDED_LFM3, meteredConfirmed)

    fun startMirage(meteredConfirmed: Boolean): StartResult =
        start(ModelDownloadKind.MIRAGE, meteredConfirmed)

    fun startDraftModel(
        preset: DraftModelManifest.Preset,
        meteredConfirmed: Boolean,
    ): StartResult {
        if (ModelDownloadCoordinator.isAnyActiveOrQueued()) {
            return StartResult.ALREADY_RUNNING
        }
        RuntimePreferences(appContext).setPendingDraftPresetId(preset.id)
        return start(ModelDownloadKind.DRAFT_MODEL, meteredConfirmed)
    }

    fun start(kind: ModelDownloadKind, meteredConfirmed: Boolean): StartResult {
        val task = taskFor(appContext, kind)
            ?: throw IllegalArgumentException("Unsupported download kind: $kind")
        if (ModelDownloadPolicies.shouldConfirmMetered(meteredNetwork, meteredConfirmed)) {
            return StartResult.METERED_NEEDS_CONFIRMATION
        }
        val filesPath = appContext.filesDir.absolutePath
        if (!ModelDownloadPolicies.hasSufficientSpace(usableSpace, filesPath, task.expectedBytes())) {
            return StartResult.INSUFFICIENT_SPACE
        }
        if (ModelDownloadCoordinator.isAnyActiveOrQueued()) {
            return StartResult.ALREADY_RUNNING
        }
        ModelDownloadCoordinator.markQueued(kind)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                if (!scheduleUserInitiatedJob(kind, task, meteredConfirmed)) {
                    ModelDownloadCoordinator.clearQueued(kind)
                    return StartResult.SCHEDULE_FAILED
                }
            } else if (!scheduleWorkManager(kind, meteredConfirmed)) {
                ModelDownloadCoordinator.clearQueued(kind)
                return StartResult.SCHEDULE_FAILED
            }
        } catch (failed: RuntimeException) {
            ModelDownloadCoordinator.clearQueued(kind)
            return StartResult.SCHEDULE_FAILED
        }
        return StartResult.STARTED
    }

    fun cancel(kind: ModelDownloadKind) {
        ModelDownloadCoordinator.requestUserCancel(kind)
        ModelDownloadCoordinator.clearQueued(kind)
        if (Build.VERSION.SDK_INT < 34) {
            WorkManager.getInstance(appContext).cancelUniqueWork(kind.workUniqueName())
        } else {
            val scheduler = appContext.getSystemService(JobScheduler::class.java)
            scheduler?.cancel(jobId(kind))
        }
    }

    private fun scheduleWorkManager(kind: ModelDownloadKind, meteredConfirmed: Boolean): Boolean {
        val network = if (meteredConfirmed) NetworkType.CONNECTED else NetworkType.UNMETERED
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(network)
            .build()
        val input = Data.Builder().putString(ModelDownloadWorker.KEY_KIND, kind.name).build()
        val request = OneTimeWorkRequest.Builder(ModelDownloadWorker::class.java)
            .setInputData(input)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            kind.workUniqueName(),
            ExistingWorkPolicy.KEEP,
            request,
        )
        return true
    }

    @android.annotation.TargetApi(34)
    private fun scheduleUserInitiatedJob(
        kind: ModelDownloadKind,
        task: ModelDownloadTask,
        meteredConfirmed: Boolean,
    ): Boolean {
        val scheduler = appContext.getSystemService(JobScheduler::class.java)
            ?: return scheduleWorkManager(kind, meteredConfirmed)
        val extras = PersistableBundle()
        extras.putString(ModelDownloadWorker.KEY_KIND, kind.name)
        val networkType = if (meteredConfirmed) {
            JobInfo.NETWORK_TYPE_ANY
        } else {
            JobInfo.NETWORK_TYPE_UNMETERED
        }
        val builder = JobInfo.Builder(
            jobId(kind),
            ComponentName(appContext, ModelDownloadJobService::class.java),
        )
            .setUserInitiated(true)
            .setRequiredNetworkType(networkType)
            .setExtras(extras)
        if (Build.VERSION.SDK_INT >= 34) {
            builder.setEstimatedNetworkBytes(task.expectedBytes(), 0L)
        }
        return try {
            scheduler.schedule(builder.build()) == JobScheduler.RESULT_SUCCESS
        } catch (e: SecurityException) {
            false
        }
    }

    fun insufficientSpaceRequiredBytes(kind: ModelDownloadKind): Long {
        val task = taskFor(appContext, kind) ?: return 0L
        return task.expectedBytes() + ModelDownloadPolicies.FREE_SPACE_MARGIN_BYTES
    }

    fun insufficientSpaceUsableBytes(): Long =
        usableSpace.usableBytes(appContext.filesDir.absolutePath)

    companion object {
        @Volatile
        private var instance: ModelDownloadManager? = null

        @JvmStatic
        fun getInstance(context: Context): ModelDownloadManager {
            var result = instance
            if (result == null) {
                synchronized(ModelDownloadManager::class.java) {
                    result = instance
                    if (result == null) {
                        result = ModelDownloadManager(context)
                        instance = result
                    }
                }
            }
            return requireNotNull(result)
        }

        @JvmStatic
        @JvmName("resetInstanceForTests")
        internal fun resetInstanceForTests() {
            instance = null
        }

        @JvmStatic
        fun taskFor(context: Context, kind: ModelDownloadKind?): ModelDownloadTask? =
            when (kind) {
                ModelDownloadKind.CACTUS_WHISTLE -> CactusWhistleModelDownloadTask(context)
                ModelDownloadKind.TINY_VOCA -> TinyVocaPackDownloadTask(context)
                ModelDownloadKind.TSTT -> TsttModelDownloadTask(context)
                ModelDownloadKind.PARAKEET_V3 -> ParakeetTdtV3DownloadTask(context)
                ModelDownloadKind.SPEAKER_DIARIZATION -> SpeakerDiarizationDownloadTask(context)
                ModelDownloadKind.NEMOTRON_STREAMING_ASR -> NemotronStreamingAsrDownloadTask(context)
                ModelDownloadKind.NEMOTRON_STREAMING_DIAR -> NemotronStreamingDiarizerDownloadTask(context)
                ModelDownloadKind.RECOMMENDED_LFM3 -> RecommendedModelDownloadTask(context)
                ModelDownloadKind.MIRAGE -> CactusMirageModelDownloadTask(context)
                ModelDownloadKind.DRAFT_MODEL -> DraftModelDownloadTask(context)
                null -> null
            }

        private fun jobId(kind: ModelDownloadKind): Int =
            when (kind) {
                ModelDownloadKind.CACTUS_WHISTLE -> ModelDownloadJobService.JOB_ID_WHISTLE
                ModelDownloadKind.TINY_VOCA -> ModelDownloadJobService.JOB_ID_TINY_VOCA
                ModelDownloadKind.TSTT -> ModelDownloadJobService.JOB_ID_TSTT
                ModelDownloadKind.PARAKEET_V3 -> ModelDownloadJobService.JOB_ID_PARAKEET_V3
                ModelDownloadKind.SPEAKER_DIARIZATION ->
                    ModelDownloadJobService.JOB_ID_SPEAKER_DIARIZATION
                ModelDownloadKind.NEMOTRON_STREAMING_ASR ->
                    ModelDownloadJobService.JOB_ID_NEMOTRON_STREAMING_ASR
                ModelDownloadKind.NEMOTRON_STREAMING_DIAR ->
                    ModelDownloadJobService.JOB_ID_NEMOTRON_STREAMING_DIAR
                ModelDownloadKind.RECOMMENDED_LFM3 ->
                    ModelDownloadJobService.JOB_ID_RECOMMENDED_LFM3
                ModelDownloadKind.MIRAGE -> ModelDownloadJobService.JOB_ID_MIRAGE
                ModelDownloadKind.DRAFT_MODEL -> ModelDownloadJobService.JOB_ID_DRAFT_MODEL
            }
    }
}
