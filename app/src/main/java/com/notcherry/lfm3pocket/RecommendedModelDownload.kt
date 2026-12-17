package com.notcherry.lfm3pocket

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Process-wide state for the one-tap recommended model download, fed by
 * [RecommendedModelDownloadTask] callbacks and observed by the empty-chat
 * card. Scheduling, metered confirmation, free-space checks, foreground
 * execution and cancellation stay with [ModelDownloadManager] /
 * [ModelDownloadCoordinator]; this holder only maps outcomes to UI
 * states and error kinds. Partials survive cancel/failure for resume.
 */
@Suppress("TooManyFunctions")
object RecommendedModelDownload {
    enum class ErrorKind {
        NETWORK,
        INTERRUPTED,
        CHECKSUM,
        HTTP,
        SPACE,
        SCHEDULE,
        UNSUPPORTED,
        UNKNOWN,
    }

    data class Failure(
        val kind: ErrorKind,
        val detail: String = "",
        val requiredBytes: Long = 0L,
        val usableBytes: Long = 0L,
    )

    sealed interface State {
        data class Idle(val partialBytes: Long) : State

        data class Running(val writtenBytes: Long, val totalBytes: Long) : State

        data class Failed(val failure: Failure, val partialBytes: Long) : State

        data class Cancelled(val partialBytes: Long) : State

        data class Done(val modelId: String) : State
    }

    private val mutableState = MutableStateFlow<State>(State.Idle(0L))
    val state: StateFlow<State> = mutableState.asStateFlow()

    private var modelReadyListener: ((String) -> Unit)? = null
    private var pendingModelId: String? = null

    /** Starts/resumes via the managed machinery; metered leaves state untouched. */
    /**
     * Registers the auto-load callback (MainActivity). A finish with no
     * listener bound is delivered on bind; the model is also the library
     * default, so cold-start preload covers process death.
     */
    fun bindModelReady(listener: (String) -> Unit) {
        modelReadyListener = listener
        pendingModelId?.let { modelId ->
            pendingModelId = null
            listener(modelId)
        }
    }

    fun unbindModelReady(listener: (String) -> Unit) {
        if (modelReadyListener === listener) modelReadyListener = null
    }

    internal fun notifyProgress(writtenBytes: Long, totalBytes: Long) {
        mutableState.value = State.Running(writtenBytes, totalBytes)
    }

    internal fun notifyDone(modelId: String) {
        mutableState.value = State.Done(modelId)
        val listener = modelReadyListener
        if (listener != null) {
            listener(modelId)
        } else {
            pendingModelId = modelId
        }
    }

    internal fun notifyError(failure: Failure, partialBytes: Long) {
        mutableState.value = State.Failed(failure, partialBytes)
    }

    internal fun notifyCancelled(partialBytes: Long) {
        mutableState.value = State.Cancelled(partialBytes)
    }

    internal fun resetForTests() {
        mutableState.value = State.Idle(0L)
        modelReadyListener = null
        pendingModelId = null
    }

    /** Maps a download failure to the error kind the UI explains and repairs. */
    internal fun classify(error: Throwable): Failure = when (error) {
        is PackChecksumException -> Failure(ErrorKind.CHECKSUM)
        is PackHttpException -> Failure(ErrorKind.HTTP, detail = error.statusCode.toString())
        is PackInterruptedException -> Failure(ErrorKind.INTERRUPTED)
        is UnknownHostException,
        is ConnectException,
        is NoRouteToHostException,
        is SocketTimeoutException,
        -> Failure(ErrorKind.NETWORK)
        is IOException -> if (error.message?.contains("No space") == true) {
            Failure(ErrorKind.SPACE)
        } else {
            Failure(ErrorKind.UNKNOWN, detail = error.message.orEmpty())
        }
        else -> Failure(ErrorKind.UNKNOWN, detail = error.message.orEmpty())
    }

}
