package com.notcherry.lfm3pocket

import android.content.Context
import android.os.Handler
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSpokenOutputLifecycleTest {
    private fun repoRoot(): Path {
        var dir = Path.of("").toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) dir = dir.parent
        assertNotNull(dir)
        return dir!!
    }

    @Test
    fun stopCallsEngineStopAndEmitsPolicyFalseOnlyWhenBusy() {
        val worker = LinkedBlockingQueue<Runnable>()
        val host = RecordingHost(Executor { worker.offer(it) })
        val spoken = VoiceSpokenOutput(host)

        spoken.stop()
        assertEquals(0, host.engineStops.get())
        assertEquals(0, host.policyEvents.size)

        spoken.speakExact("Hello", Locale.US, null)
        assertTrue(spoken.isBusy())
        spoken.stop()
        assertFalse(spoken.isBusy())
        assertEquals(1, host.engineStops.get())
        assertEquals(listOf(false), host.policyEvents)
    }

    @Test
    fun staleCancelledUtteranceDoesNotClobberNewUtterance() {
        val worker = LinkedBlockingQueue<Runnable>()
        val host = RecordingHost(Executor { worker.offer(it) })
        val spoken = VoiceSpokenOutput(host)

        val firstCompleted = AtomicBoolean()
        val secondCompleted = AtomicBoolean()

        // Start utterance 1 (queued on worker, not yet run), then cancel it and start utterance 2.
        spoken.speakExact("First", Locale.US, Runnable { firstCompleted.set(true) })
        spoken.stop()
        spoken.speakExact("Second", Locale.US, Runnable { secondCompleted.set(true) })
        assertTrue(spoken.isBusy())

        // Run stale utterance 1 first — it must NOT clear busy or run firstCompleted.
        worker.poll()!!.run()
        assertFalse(firstCompleted.get())
        assertTrue("Stale utterance must not clear busy for active utterance 2", spoken.isBusy())

        // Now run active utterance 2 — it completes cleanly.
        worker.poll()!!.run()
        assertTrue(secondCompleted.get())
        assertFalse(spoken.isBusy())
        assertFalse(firstCompleted.get())
    }

    @Test
    fun zeroModelHandleWithoutTtsEmitsPlaybackPolicyFalseAndCompletes() {
        val host = RecordingHost(Executor { it.run() }, handle = 0L)
        val spoken = VoiceSpokenOutput(host)
        val completed = AtomicBoolean()

        spoken.speakExact("Offline test", Locale.US, Runnable { completed.set(true) })

        assertTrue(completed.get())
        assertEquals(listOf(false), host.policyEvents)
        assertFalse(spoken.isBusy())
    }

    @Test
    fun runtimeClosesSpokenOutputAndCachesTinyVoca() {
        val root = repoRoot()
        val runtimeSrc =
            root.resolve("app/src/main/java/com/notcherry/lfm3pocket/VoiceActionRuntime.kt")
                .toFile().readText()
        val closeIdx = runtimeSrc.indexOf("override fun close()")
        val closeBlock = runtimeSrc.substring(closeIdx, runtimeSrc.indexOf("\n    }", closeIdx))
        assertTrue("VoiceActionRuntime.close() must call spoken.close()", closeBlock.contains("spoken.close()"))

        val spokenSrc =
            root.resolve("app/src/main/java/com/notcherry/lfm3pocket/VoiceSpokenOutput.kt")
                .toFile().readText()
        assertTrue(spokenSrc.contains("class VoiceSpokenOutput(private val host: Host) : AutoCloseable"))
        assertTrue(spokenSrc.contains("systemTts?.shutdown()"))
        assertTrue(spokenSrc.contains("resetCachedTinyVoca()"))
        assertTrue(spokenSrc.contains("private fun acquireTinyVoca("))
        assertTrue(spokenSrc.contains("cachedTinyVoca"))
    }

    private class RecordingHost(
        private val executor: Executor,
        private val handle: Long = 1L,
    ) : VoiceSpokenOutput.Host {
        val engineStops = AtomicInteger()
        val policyEvents = mutableListOf<Boolean>()

        override fun modelHandle(): Long = handle

        override fun engine(): InferenceEngine = object : InferenceEngine {
            override fun loadModel(modelPath: String?, projectorPath: String?): Long = 0L
            override fun unloadModel(handle: Long) = Unit
            override fun generate(
                handle: Long,
                prompt: String?,
                mediaPath: String?,
                maxTokens: Int,
                sink: InferenceEngine.TokenSink?,
            ): String? = null
            override fun generateSpeech(
                handle: Long,
                prompt: String?,
                options: SpeechOptions?,
                sink: InferenceEngine.AudioSink?,
            ): String = "no audio"
            override fun stop() {
                engineStops.incrementAndGet()
            }
            override fun resetStop() = Unit
        }

        override fun playback(): PlaybackController = PlaybackController(
            { throw UnsupportedOperationException() },
            { true },
            {},
            Runnable::run,
            Runnable::run,
            { _, _ -> },
        )

        override fun worker(): Executor = executor
        override fun main(): Handler? = null
        override fun app(): Context? = null
        override fun onSpeechUi(active: Boolean, status: String) = Unit
        override fun onPlaybackPolicy(playing: Boolean) {
            policyEvents.add(playing)
        }
        override fun policySpeechStarted() = Unit
    }
}
