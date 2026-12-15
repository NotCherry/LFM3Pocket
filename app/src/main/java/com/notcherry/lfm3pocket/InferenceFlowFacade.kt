package com.notcherry.lfm3pocket

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.ExecutorService
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Typed events emitted by [InferenceFlowFacade.stream] in token order.
 * Errors are surfaced as [Failed] rather than nullable return values.
 */
sealed interface InferenceEvent {
    data class Token(val text: String) : InferenceEvent
    data class Progress(val stage: String, val done: Int, val total: Int) : InferenceEvent
    data class Failed(val error: String) : InferenceEvent
    data object Completed : InferenceEvent
}

/** Parameters for a single streaming generation request. */
data class InferenceRequest(
    val handle: Long,
    val prompt: String,
    val maxTokens: Int,
    val mediaPaths: List<String> = emptyList(),
    val grammar: String? = null,
    val grammarTrigger: String? = null,
)

/**
 * Coroutines/Flow facade over [InferenceEngine] (ADR 0070 Stage 2).
 *
 * All blocking native/engine calls run exclusively on the supplied [inferenceDispatcher]
 * (wrapping the single `hanami-infer` worker thread via [fromExecutor]). Cancelling collection
 * invokes [InferenceEngine.stop] synchronously via `invokeOnCancellation` without waiting for
 * `hanami-infer` to become idle, while normal completion never calls `stop()`.
 */
class InferenceFlowFacade(
    private val engine: InferenceEngine,
    private val inferenceDispatcher: CoroutineDispatcher,
) {
    fun stream(request: InferenceRequest): Flow<InferenceEvent> =
        channelFlow {
            val generationJob = launch(inferenceDispatcher) {
                runGeneration(request)
            }
            suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation {
                    engine.stop()
                }
                generationJob.invokeOnCompletion { cause ->
                    if (cont.isActive) {
                        if (cause != null && cause !is CancellationException) {
                            cont.resumeWithException(cause)
                        } else {
                            cont.resume(Unit)
                        }
                    }
                }
            }
        }

    @Suppress("TooGenericExceptionCaught")
    private fun ProducerScope<InferenceEvent>.runGeneration(request: InferenceRequest) {
        val sink = object : InferenceEngine.TokenSink {
            override fun onToken(piece: String?) {
                if (piece.isNullOrEmpty()) return
                if (!emitOrStop(InferenceEvent.Token(piece))) {
                    engine.stop()
                }
            }

            override fun onProgress(stage: String?, done: Int, total: Int) {
                if (stage.isNullOrEmpty()) return
                if (!emitOrStop(InferenceEvent.Progress(stage, done, total))) {
                    engine.stop()
                }
            }
        }
        try {
            engine.resetStop()
            val error = invokeEngine(request, sink)
            if (isActive) {
                val terminal = if (error.isNullOrEmpty()) InferenceEvent.Completed else InferenceEvent.Failed(error)
                emitOrStop(terminal)
            }
        } catch (cancelled: CancellationException) {
            engine.stop()
            throw cancelled
        } catch (t: Throwable) {
            if (isActive) {
                emitOrStop(InferenceEvent.Failed(t.message ?: t.javaClass.simpleName))
            }
        }
    }

    private fun ProducerScope<InferenceEvent>.emitOrStop(event: InferenceEvent): Boolean {
        if (!isActive) return false
        return try {
            trySendBlocking(event).isSuccess
        } catch (_: CancellationException) {
            false
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun invokeEngine(request: InferenceRequest, sink: InferenceEngine.TokenSink): String? {
        val mediaArray: Array<String?> = request.mediaPaths.toTypedArray()
        return if (request.grammar.isNullOrEmpty() && request.grammarTrigger.isNullOrEmpty()) {
            engine.generateWithMedia(request.handle, request.prompt, mediaArray, request.maxTokens, sink)
        } else {
            engine.generateWithMediaAndGrammar(
                request.handle,
                request.prompt,
                mediaArray,
                request.maxTokens,
                request.grammar,
                request.grammarTrigger,
                sink,
            )
        }
    }

    companion object {
        /**
         * Wraps the existing `hanami-infer` [ExecutorService] in a [CoroutineDispatcher]
         * without creating any new threads or executors.
         */
        @JvmStatic
        fun fromExecutor(engine: InferenceEngine, inferenceExecutor: ExecutorService): InferenceFlowFacade =
            InferenceFlowFacade(engine, inferenceExecutor.asCoroutineDispatcher())
    }
}
