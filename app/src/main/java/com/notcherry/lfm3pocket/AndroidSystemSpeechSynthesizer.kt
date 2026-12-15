package com.notcherry.lfm3pocket

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** System TTS fallback for English when tiny-voca is unavailable. */
class AndroidSystemSpeechSynthesizer(context: Context) {
    private val context: Context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val slot: SystemSpeechEngineSlot<TextToSpeech> = SystemSpeechEngineSlot(
        SystemSpeechEngineSlot.MainPoster { task -> main.post(task) },
        object : SystemSpeechEngineSlot.EngineOps<TextToSpeech> {
            override fun stopEngine(engine: TextToSpeech) {
                try {
                    engine.stop()
                } catch (_: IllegalStateException) {
                }
            }

            override fun shutdownEngine(engine: TextToSpeech) {
                try {
                    engine.shutdown()
                } catch (_: Exception) {
                }
            }
        },
    )
    private val sessionSeq = AtomicLong()

    @Volatile
    private var speaking: Boolean = false

    @Volatile
    private var sessionActive: Boolean = false

    @Volatile
    private var currentSessionId: Long = 0

    @Volatile
    private var stopRequested: Boolean = false

    fun isSpeaking(): Boolean {
        return speaking || sessionActive
    }

    interface Callback {
        fun onDone()

        fun onError(message: String)
    }

    fun stop() {
        stopRequested = true
        main.post {
            val tts = slot.currentEngine()
            if (tts != null) {
                try {
                    tts.stop()
                } catch (_: IllegalStateException) {
                }
            }
        }
    }

    private fun clearSpeakingForSession(sessionId: Long) {
        if (sessionId != currentSessionId) return
        speaking = false
        sessionActive = false
    }

    private fun shutdownSession(victim: TextToSpeech?, sessionId: Long) {
        slot.cancelSession(sessionId)
        slot.shutdownOnMain(victim, sessionId) { clearSpeakingForSession(sessionId) }
    }

    fun speak(locale: Locale?, text: String?, callback: Callback?) {
        // Java String.isBlank() uses Character.isWhitespace; Kotlin isBlank() also
        // counts space separators (e.g. U+00A0), so spell out the Java semantics.
        if (text == null || text.all { Character.isWhitespace(it) }) {
            callback?.onError("Nothing to speak")
            return
        }
        stopRequested = false
        val sessionId = sessionSeq.incrementAndGet()
        currentSessionId = sessionId
        sessionActive = true
        val ready = CountDownLatch(1)
        val initError = AtomicReference<String?>()
        val sessionEngine = AtomicReference<TextToSpeech?>()
        main.post {
            val holder = arrayOfNulls<TextToSpeech>(1)
            val created = TextToSpeech(context) { status ->
                if (slot.isSessionCancelled(sessionId)) {
                    ready.countDown()
                } else {
                    val tts = holder[0]
                    if (tts == null) {
                        initError.set("TextToSpeech unavailable")
                        ready.countDown()
                    } else if (status != TextToSpeech.SUCCESS) {
                        initError.set("TextToSpeech init failed")
                        ready.countDown()
                    } else {
                        var chosen = locale ?: Locale.US
                        var available = tts.isLanguageAvailable(chosen)
                        if (available < TextToSpeech.LANG_AVAILABLE) {
                            chosen = Locale.US
                            available = tts.isLanguageAvailable(chosen)
                        }
                        if (available < TextToSpeech.LANG_AVAILABLE) {
                            initError.set("No English system voice")
                            ready.countDown()
                        } else {
                            tts.setLanguage(chosen)
                            ready.countDown()
                        }
                    }
                }
            }
            holder[0] = created
            val prepared = slot.prepareNewEngine(sessionId, created)
            sessionEngine.set(prepared)
            if (prepared == null && slot.isSessionCancelled(sessionId)) {
                initError.set("Spoken response cancelled.")
                ready.countDown()
            }
        }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!ready.await(250, TimeUnit.MILLISECONDS)) {
                if (stopRequested) {
                    shutdownSession(sessionEngine.get(), sessionId)
                    callback?.onError("Spoken response cancelled.")
                    return
                }
                if (System.nanoTime() >= deadline) {
                    shutdownSession(sessionEngine.get(), sessionId)
                    callback?.onError("TextToSpeech timed out")
                    return
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            shutdownSession(sessionEngine.get(), sessionId)
            callback?.onError("Interrupted")
            return
        }
        if (stopRequested) {
            shutdownSession(sessionEngine.get(), sessionId)
            callback?.onError("Spoken response cancelled.")
            return
        }
        val initErrorValue = initError.get()
        if (initErrorValue != null) {
            shutdownSession(sessionEngine.get(), sessionId)
            callback?.onError(initErrorValue)
            return
        }
        val tts = sessionEngine.get()
        if (tts == null) {
            clearSpeakingForSession(sessionId)
            callback?.onError("TextToSpeech unavailable")
            return
        }
        if (stopRequested) {
            shutdownSession(tts, sessionId)
            callback?.onError("Spoken response cancelled.")
            return
        }
        speaking = true
        val done = CountDownLatch(1)
        val error = AtomicReference<String?>()
        tts.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                }

                override fun onDone(utteranceId: String?) {
                    done.countDown()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    error.set("System TTS error")
                    done.countDown()
                }
            },
        )
        val queued = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID)
        if (queued == TextToSpeech.ERROR) {
            shutdownSession(tts, sessionId)
            callback?.onError("Could not queue system speech")
            return
        }
        val sessionTts = tts
        Thread(
            {
                try {
                    val seconds = maxOf(15L, (text.length / 8).toLong())
                    var waited = 0L
                    while (waited < seconds * 1000L && !done.await(250, TimeUnit.MILLISECONDS)) {
                        if (stopRequested) {
                            error.set("Spoken response cancelled.")
                            break
                        }
                        waited += 250
                    }
                    if (!stopRequested && done.count > 0) {
                        error.set("System TTS timed out")
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    error.set("Interrupted")
                } finally {
                    shutdownSession(sessionTts, sessionId)
                }
                val errorValue = error.get()
                if (stopRequested) {
                    callback?.onError("Spoken response cancelled.")
                } else if (errorValue != null) {
                    callback?.onError(errorValue)
                } else {
                    callback?.onDone()
                }
            },
            "hanami-system-tts",
        ).start()
    }

    private companion object {
        const val UTTERANCE_ID = "hanami-spoken-reply"
    }
}
