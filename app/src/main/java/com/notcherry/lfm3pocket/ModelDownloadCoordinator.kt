package com.notcherry.lfm3pocket

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Process-wide single-flight execution and cancel for model downloads. */
object ModelDownloadCoordinator {
    private val IN_FLIGHT = AtomicBoolean()
    private val ACTIVE = AtomicReference<ModelDownloadKind>()
    private val CANCEL = AtomicReference<ModelDownloadCancelToken>()
    private val QUEUED = ConcurrentHashMap<ModelDownloadKind, Boolean>()

    @JvmStatic
    fun isQueued(kind: ModelDownloadKind?): Boolean = QUEUED[kind] == true

    @JvmStatic
    fun isActiveOrQueued(kind: ModelDownloadKind?): Boolean = isQueued(kind) || isDownloading(kind)

    @JvmStatic
    fun isAnyActiveOrQueued(): Boolean = IN_FLIGHT.get() || QUEUED.isNotEmpty()

    @JvmStatic
    fun activeKind(): ModelDownloadKind? = ACTIVE.get()

    @JvmStatic
    fun isDownloading(kind: ModelDownloadKind?): Boolean = IN_FLIGHT.get() && kind == ACTIVE.get()

    @JvmStatic
    fun resetForTests() {
        IN_FLIGHT.set(false)
        ACTIVE.set(null)
        CANCEL.set(null)
        QUEUED.clear()
    }

    @JvmStatic
    fun markQueued(kind: ModelDownloadKind) {
        QUEUED[kind] = true
    }

    @JvmStatic
    fun clearQueued(kind: ModelDownloadKind?) {
        QUEUED.remove(kind)
    }

    /** Returns false when another download is already running. */
    @JvmStatic
    fun tryBegin(kind: ModelDownloadKind, cancel: ModelDownloadCancelToken): Boolean {
        if (!IN_FLIGHT.compareAndSet(false, true)) return false
        ACTIVE.set(kind)
        CANCEL.set(cancel)
        return true
    }

    @JvmStatic
    fun requestUserCancel(kind: ModelDownloadKind?) {
        val token = CANCEL.get()
        if (token != null && kind == ACTIVE.get()) {
            token.requestUserCancel()
        }
    }

    @JvmStatic
    fun requestSystemStop(kind: ModelDownloadKind?) {
        val token = CANCEL.get()
        if (token != null && kind == ACTIVE.get()) {
            token.requestSystemStop()
        }
    }

    /** Synchronous run used by the worker and JVM tests. */
    @JvmStatic
    fun run(task: ModelDownloadTask, cancel: ModelDownloadCancelToken): Result {
        clearQueued(task.kind())
        if (!tryBegin(task.kind(), cancel)) {
            return Result.ALREADY_RUNNING
        }
        try {
            val progress = progressRelay(task)
            task.execute(progress, cancel)
            return Result.SUCCESS
        } catch (cancelled: ModelDownloadCancelledException) {
            return outcomeForCancel(task, cancel)
        } catch (failed: Exception) {
            if (cancel.isCancelled) {
                return outcomeForCancel(task, cancel)
            }
            if (!task.preservePartialOnFailure) {
                task.discardPartialOnly()
            }
            val message = failed.message ?: failed.toString()
            task.notifyUiError(message)
            return Result.FAILED
        } finally {
            IN_FLIGHT.set(false)
            ACTIVE.set(null)
            CANCEL.set(null)
            clearQueued(task.kind())
        }
    }

    private fun outcomeForCancel(task: ModelDownloadTask, cancel: ModelDownloadCancelToken): Result {
        if (cancel.isUserCancel) {
            task.discardPartialOnly()
            task.notifyUiCancelled()
            return Result.CANCELLED
        }
        return Result.STOPPED
    }

    private fun progressRelay(task: ModelDownloadTask): CactusWhistleModelDownloader.Progress =
        object : CactusWhistleModelDownloader.Progress {
            override fun onFile(name: String, written: Long, total: Long) {
                task.notifyUiProgress(name, written, total)
                ModelDownloadProgressRelay.onProgress(task.kind(), name, written, total)
            }

            override fun onDone(modelFile: File) {}

            override fun onError(message: String) {}
        }

    enum class Result {
        SUCCESS,
        FAILED,
        CANCELLED,
        STOPPED,
        ALREADY_RUNNING,
    }
}
