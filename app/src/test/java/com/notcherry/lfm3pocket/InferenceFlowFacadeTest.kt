package com.notcherry.lfm3pocket

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class InferenceFlowFacadeTest {
    @Test
    fun streamsProgressTokensAndCompletionInOrderWithoutCallingStop() = runTest {
        val engine = FakeStreamingEngine(
            progress = listOf(Triple("prefill", 1, 2), Triple("prefill", 2, 2)),
            tokens = listOf("Hel", "lo", " world"),
            errorToReturn = null,
        )
        val facade = InferenceFlowFacade(engine, StandardTestDispatcher(testScheduler))

        val events = facade.stream(InferenceRequest(handle = 42L, prompt = "Hi", maxTokens = 64)).toList()

        assertEquals(
            listOf(
                InferenceEvent.Progress("prefill", 1, 2),
                InferenceEvent.Progress("prefill", 2, 2),
                InferenceEvent.Token("Hel"),
                InferenceEvent.Token("lo"),
                InferenceEvent.Token(" world"),
                InferenceEvent.Completed,
            ),
            events,
        )
        assertEquals(1, engine.resetStopCount.get())
        assertEquals(0, engine.stopCount.get())
    }

    @Test
    fun emitsFailedWhenEngineReturnsErrorString() = runTest {
        val engine = FakeStreamingEngine(
            tokens = listOf("partial"),
            errorToReturn = "Context limit reached",
        )
        val facade = InferenceFlowFacade(engine, StandardTestDispatcher(testScheduler))

        val events = facade.stream(InferenceRequest(handle = 7L, prompt = "Test", maxTokens = 16)).toList()

        assertEquals(
            listOf(
                InferenceEvent.Token("partial"),
                InferenceEvent.Failed("Context limit reached"),
            ),
            events,
        )
        assertEquals(0, engine.stopCount.get())
    }

    @Test
    fun forwardsMediaPathsAndGrammarArguments() = runTest {
        val engine = FakeStreamingEngine(tokens = listOf("ok"))
        val facade = InferenceFlowFacade(engine, StandardTestDispatcher(testScheduler))

        val events = facade.stream(
            InferenceRequest(
                handle = 9L,
                prompt = "Describe <__media__>",
                maxTokens = 32,
                mediaPaths = listOf("/tmp/photo.jpg"),
                grammar = "root ::= \"ok\"",
                grammarTrigger = LfmToolGrammar.LAZY_TRIGGER_PATTERN,
            ),
        ).toList()

        assertEquals(listOf(InferenceEvent.Token("ok"), InferenceEvent.Completed), events)
        assertEquals(listOf("/tmp/photo.jpg"), engine.lastMediaPaths.get())
        assertEquals("root ::= \"ok\"", engine.lastGrammar.get())
        assertEquals(LfmToolGrammar.LAZY_TRIGGER_PATTERN, engine.lastGrammarTrigger.get())
    }

    @Test
    fun cancellingBlockedGenerationOnSingleThreadExecutorCallsStopImmediately() = runTest {
        val started = CountDownLatch(1)
        val stopSignal = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "hanami-infer-test")
        }
        try {
            val engine = FakeStreamingEngine(
                tokens = listOf("first", "second"),
                onGenerateThread = {
                    started.countDown()
                    stopSignal.await(5, TimeUnit.SECONDS)
                },
                onStop = { stopSignal.countDown() },
            )
            val facade = InferenceFlowFacade.fromExecutor(engine, executor)
            val collectorJob = launch {
                facade.stream(InferenceRequest(handle = 1L, prompt = "Block", maxTokens = 10)).toList()
            }
            testScheduler.runCurrent()

            assertTrue("Expected generation to start on hanami-infer-test", started.await(5, TimeUnit.SECONDS))
            collectorJob.cancel()
            collectorJob.join()

            assertTrue("Expected engine.stop() to fire on cancellation", engine.stopCount.get() >= 1)
            assertEquals(0L, stopSignal.count)
        } finally {
            stopSignal.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun fromExecutorRunsOnInferenceWorkerThread() = runTest {
        val workerName = AtomicReference<String>()
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "hanami-infer-test")
        }
        try {
            val engine = FakeStreamingEngine(
                tokens = listOf("done"),
                onGenerateThread = { workerName.set(Thread.currentThread().name) },
            )
            val facade = InferenceFlowFacade.fromExecutor(engine, executor)

            val events = facade.stream(InferenceRequest(handle = 5L, prompt = "Ping", maxTokens = 8))
                .take(2)
                .toList()

            assertEquals(listOf(InferenceEvent.Token("done"), InferenceEvent.Completed), events)
            val actualThread = workerName.get() ?: ""
            assertTrue(
                "Expected hanami-infer-test thread, got: $actualThread",
                actualThread.startsWith("hanami-infer-test"),
            )
        } finally {
            executor.shutdownNow()
        }
    }

    private class FakeStreamingEngine(
        private val progress: List<Triple<String, Int, Int>> = emptyList(),
        private val tokens: List<String> = emptyList(),
        private val errorToReturn: String? = null,
        private val onGenerateThread: () -> Unit = {},
        private val onStop: () -> Unit = {},
    ) : InferenceEngine {
        val stopCount = AtomicInteger(0)
        val resetStopCount = AtomicInteger(0)
        val stopped = AtomicBoolean(false)
        val lastMediaPaths = AtomicReference<List<String>>(emptyList())
        val lastGrammar = AtomicReference<String?>(null)
        val lastGrammarTrigger = AtomicReference<String?>(null)

        override fun loadModel(modelPath: String?, projectorPath: String?): Long = 1L
        override fun unloadModel(handle: Long) = Unit

        override fun generate(
            handle: Long,
            prompt: String?,
            mediaPath: String?,
            maxTokens: Int,
            sink: InferenceEngine.TokenSink?,
        ): String? = runGenerate(if (mediaPath == null) emptyList() else listOf(mediaPath), null, null, sink)

        override fun generateWithMedia(
            handle: Long,
            prompt: String?,
            mediaPaths: Array<String?>?,
            maxTokens: Int,
            sink: InferenceEngine.TokenSink?,
        ): String? = runGenerate(mediaPaths?.filterNotNull() ?: emptyList(), null, null, sink)

        override fun generateWithMediaAndGrammar(
            handle: Long,
            prompt: String?,
            mediaPaths: Array<String?>?,
            maxTokens: Int,
            grammar: String?,
            grammarTrigger: String?,
            sink: InferenceEngine.TokenSink?,
        ): String? = runGenerate(mediaPaths?.filterNotNull() ?: emptyList(), grammar, grammarTrigger, sink)

        private fun runGenerate(
            media: List<String>,
            grammar: String?,
            grammarTrigger: String?,
            sink: InferenceEngine.TokenSink?,
        ): String? {
            onGenerateThread()
            lastMediaPaths.set(media)
            lastGrammar.set(grammar)
            lastGrammarTrigger.set(grammarTrigger)
            for ((stage, done, total) in progress) {
                if (stopped.get()) break
                sink?.onProgress(stage, done, total)
            }
            for (token in tokens) {
                if (stopped.get()) break
                sink?.onToken(token)
            }
            return errorToReturn
        }

        override fun stop() {
            stopped.set(true)
            stopCount.incrementAndGet()
            onStop()
        }

        override fun resetStop() {
            stopped.set(false)
            resetStopCount.incrementAndGet()
        }
    }
}
