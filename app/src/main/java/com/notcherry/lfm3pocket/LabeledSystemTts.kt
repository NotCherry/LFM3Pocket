package com.notcherry.lfm3pocket

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Labelled Android [TextToSpeech] fallback when Omni has no gen_audio. */
internal class LabeledSystemTts(context: Context) {
    interface Callback {
        fun onStarted()

        fun onFinished(status: String)

        fun onError(message: String)
    }

    private enum class InitState { INITIALIZING, READY, FAILED, SHUTDOWN }

    private class PendingSpeak(
        val text: String,
        val languageTag: String?,
        val callback: Callback,
    ) {
        var timeout: Runnable? = null
    }

    private val context: Context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var initState = InitState.INITIALIZING
    private var pending: PendingSpeak? = null

    init {
        val init = Runnable {
            if (initState == InitState.SHUTDOWN) return@Runnable
            engine = TextToSpeech(this.context) { status ->
                main.post { onEngineInit(status) }
            }
        }
        if (Looper.myLooper() == main.looper) init.run() else main.post(init)
    }

    private fun onEngineInit(status: Int) {
        if (initState == InitState.SHUTDOWN) {
            val current = engine
            if (current != null) {
                try {
                    current.shutdown()
                } catch (_: Exception) {
                }
                engine = null
            }
            return
        }
        val queued = takePending()
        if (status == TextToSpeech.SUCCESS && engine != null) {
            initState = InitState.READY
            if (queued != null) {
                startSpeakingNow(queued.text, queued.languageTag, queued.callback)
            }
        } else {
            initState = InitState.FAILED
            queued?.callback?.onError("System voice (labelled TTS) is not ready")
        }
    }

    fun speak(text: String?, languageTag: String?, callback: Callback) {
        // Java String.isBlank() uses Character.isWhitespace; Kotlin isBlank() also
        // counts space separators (e.g. U+00A0), so spell out the Java semantics.
        if (text == null || text.all { Character.isWhitespace(it) }) {
            callback.onError("Nothing to speak")
            return
        }
        val work = Runnable {
            if (initState == InitState.READY && engine != null) {
                startSpeakingNow(text, languageTag, callback)
                return@Runnable
            }
            if (initState == InitState.INITIALIZING) {
                takePending()
                val queued = PendingSpeak(text, languageTag, callback)
                val timeout = Runnable {
                    if (pending === queued) {
                        pending = null
                        callback.onError("System voice (labelled TTS) timed out initializing")
                    }
                }
                queued.timeout = timeout
                pending = queued
                main.postDelayed(timeout, INIT_TIMEOUT_MS)
                return@Runnable
            }
            callback.onError("System voice (labelled TTS) is not ready")
        }
        if (Looper.myLooper() == main.looper) work.run() else main.post(work)
    }

    private fun startSpeakingNow(text: String, languageTag: String?, callback: Callback) {
        val current = engine
        if (current == null) {
            callback.onError("System voice (labelled TTS) is not ready")
            return
        }
        val locale = AppLanguage.ttsLocale(context, languageTag)
        val lang = current.setLanguage(locale)
        if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
            // Engine lacks the app/detected voice: system locale, then US.
            val system = AppLanguage.systemLocale()
            val systemLang = if (system != locale) {
                current.setLanguage(system)
            } else {
                lang
            }
            if (systemLang == TextToSpeech.LANG_MISSING_DATA ||
                systemLang == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                current.setLanguage(Locale.US)
            }
        }
        val completed = AtomicBoolean()
        current.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    callback.onStarted()
                }

                override fun onDone(utteranceId: String?) {
                    if (completed.compareAndSet(false, true)) {
                        callback.onFinished("System voice (labelled TTS)")
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (completed.compareAndSet(false, true)) {
                        callback.onError("System voice playback failed")
                    }
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    if (completed.compareAndSet(false, true)) {
                        callback.onFinished("System voice stopped")
                    }
                }
            },
        )
        val code = current.speak(text, TextToSpeech.QUEUE_FLUSH, null, "hanami-voice-action")
        if (code != TextToSpeech.SUCCESS && completed.compareAndSet(false, true)) {
            callback.onError("System voice could not start")
        }
    }

    private fun takePending(): PendingSpeak? {
        val queued = pending
        pending = null
        val timeout = queued?.timeout
        if (timeout != null) {
            main.removeCallbacks(timeout)
        }
        return queued
    }

    fun stopSpeaking() {
        main.post {
            takePending()
            val current = engine
            if (current != null) {
                try {
                    current.stop()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun shutdown() {
        main.post {
            initState = InitState.SHUTDOWN
            takePending()
            val current = engine
            if (current != null) {
                try {
                    current.stop()
                } catch (_: Exception) {
                }
                try {
                    current.shutdown()
                } catch (_: Exception) {
                }
                engine = null
            }
        }
    }

    private companion object {
        const val INIT_TIMEOUT_MS = 5_000L
    }
}
