package com.notcherry.lfm3pocket

import android.content.Context
import android.os.Handler
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Spoken replies for voice actions: prefer Omni `generateSpeech`, otherwise labelled system TTS.
 * Confirm read-backs use the exact [ToolCoordinator.describe] bytes (no paraphrase).
 */
@Suppress("TooManyFunctions") // Mechanical conversion; preserves existing Java API.
class VoiceSpokenOutput(private val host: Host) : AutoCloseable {
    interface Host {
        fun modelHandle(): Long
        fun engine(): InferenceEngine
        fun playback(): PlaybackController
        fun worker(): Executor
        fun main(): Handler?
        fun app(): Context?
        fun onSpeechUi(active: Boolean, status: String)
        fun onPlaybackPolicy(playing: Boolean)
        fun policySpeechStarted()
    }

    private class QueuedSpeak(
        val text: String,
        val locale: Locale?,
        val onComplete: Runnable?,
        val uiStatus: String?,
    )

    private var systemTts: LabeledSystemTts? = null
    private val tinyVocaLock = Any()
    private var cachedTinyVoca: TinyVocaOnnxRuntime? = null
    private val busy = AtomicBoolean()
    private val speechGeneration = AtomicLong()
    private val speakQueue = ConcurrentLinkedQueue<QueuedSpeak>()

    @Volatile
    private var pendingComplete: Runnable? = null

    @Volatile
    private var pendingCompleteGeneration: Long = 0

    @Volatile
    private var activeUtteranceGeneration: Long = 0

    @Volatile
    private var lastPath: String = "omni"

    fun lastSpokenPath(): String = lastPath

    fun isBusy(): Boolean = busy.get()

    @JvmName("currentSpeechGeneration")
    internal fun currentSpeechGeneration(): Long = speechGeneration.get()

    /** Drop deferred `onComplete` hooks without tearing down in-flight PCM/TTS. */
    @JvmName("invalidateDeferredCompletions")
    internal fun invalidateDeferredCompletions() {
        speechGeneration.incrementAndGet()
        speakQueue.clear()
        pendingComplete = null
    }

    fun stop() {
        speechGeneration.incrementAndGet()
        speakQueue.clear()
        pendingComplete = null
        val wasBusy = busy.getAndSet(false)
        if (wasBusy) host.engine().stop()
        host.playback().stop()
        val tts = systemTts
        tts?.stopSpeaking()
        host.onSpeechUi(false, "")
        if (wasBusy) host.onPlaybackPolicy(false)
    }

    override fun close() {
        stop()
        systemTts?.shutdown()
        systemTts = null
        resetCachedTinyVoca()
    }

    /** Called when Omni PCM playback reaches idle — runs any deferred `onComplete`. */
    @JvmName("onPlaybackIdle")
    internal fun onPlaybackIdle() {
        val done = pendingComplete
        val gen = pendingCompleteGeneration
        pendingComplete = null
        busy.set(false)
        if (done != null && gen == speechGeneration.get()) done.run()
        drainQueue()
    }

    fun speakExact(exactText: String?, locale: Locale?, onComplete: Runnable?) {
        speakExact(exactText, locale, onComplete, null)
    }

    fun speakExact(exactText: String?, locale: Locale?, onComplete: Runnable?, uiStatus: String?) {
        // Java String.isBlank() uses Character.isWhitespace; Kotlin isBlank() also
        // counts space separators (e.g. U+00A0), so spell out the Java semantics.
        if (exactText == null || exactText.all { Character.isWhitespace(it) }) {
            onComplete?.run()
            return
        }
        if (!busy.compareAndSet(false, true)) {
            speakQueue.offer(QueuedSpeak(exactText, locale, onComplete, uiStatus))
            return
        }
        beginSpeak(exactText, locale, onComplete, uiStatus)
    }

    private fun beginSpeak(exactText: String, locale: Locale?, onComplete: Runnable?, uiStatus: String?) {
        activeUtteranceGeneration = speechGeneration.get()
        val language: String = if (locale == null) "en" else locale.language
        val voice = "female"
        val spoken = SpeechPrompt.spokenText(exactText)
        host.policySpeechStarted()
        host.onSpeechUi(true, uiStatus ?: "Generating spoken response locally…")
        val utteranceGeneration = activeUtteranceGeneration
        host.worker().execute { routeAndSpeak(spoken, language, voice, onComplete, utteranceGeneration) }
    }

    private fun routeAndSpeak(
        spoken: String,
        language: String,
        voice: String,
        onComplete: Runnable?,
        utteranceGeneration: Long,
    ) {
        if (utteranceGeneration != speechGeneration.get()) {
            postToMain(Runnable { utteranceFailedCleanup(utteranceGeneration) })
            return
        }
        var backend = SpeechReplyBackend.OMNI
        val context = host.app()
        if (context != null) {
            val prefs = RuntimePreferences(context)
            if (prefs.tinyVocaEnglishTtsEnabled()) {
                backend = SpeechReplyRouter(prefs, TinyVocaPackStore(context)).select(spoken)
            }
        }
        if (backend == SpeechReplyBackend.TINY_VOCA) {
            generateTinyVoca(spoken, language, onComplete, utteranceGeneration)
            return
        }
        if (backend == SpeechReplyBackend.SYSTEM_TTS) {
            postToMain(Runnable { fallbackSystem(spoken, language, null, onComplete, utteranceGeneration) })
            return
        }
        if (host.modelHandle() == 0L) {
            postToMain(
                Runnable {
                    fallbackSystem(spoken, language, "No local Omni model loaded", onComplete, utteranceGeneration)
                },
            )
            return
        }
        generateOmni(spoken, language, voice, onComplete, utteranceGeneration)
    }

    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    private fun generateTinyVoca(
        spoken: String,
        language: String,
        onComplete: Runnable?,
        utteranceGeneration: Long,
    ) {
        var audio = ByteArray(0)
        var sampleRate = 24_000
        var error: String? = null
        var cancelled = false
        try {
            val synth = acquireTinyVoca(host.app())
            sampleRate = synth.sampleRateHz()
            audio = synth.synthesizePcm16(
                spoken,
                "F2",
                TinyVocaOnnxRuntime.SpeechCancellation {
                    utteranceGeneration != speechGeneration.get()
                },
            )
        } catch (_: SpeechSynthesisCancelled) {
            cancelled = true
        } catch (thrown: Throwable) {
            resetCachedTinyVoca()
            error = thrown.message ?: thrown.toString()
        }
        if (cancelled || utteranceGeneration != speechGeneration.get()) {
            postToMain(Runnable { utteranceFailedCleanup(utteranceGeneration) })
            return
        }
        val pcm = audio
        val format = intArrayOf(sampleRate, 1, 16)
        val fail = error
        postToMain(
            Runnable {
                finishPcm("tiny_voca", fail, pcm, format, spoken, language, onComplete, utteranceGeneration)
            },
        )
    }

    private fun acquireTinyVoca(context: Context?): TinyVocaOnnxRuntime =
        synchronized(tinyVocaLock) {
            val existing = cachedTinyVoca
            if (existing != null && context != null && TinyVocaPackStore(context).isReady()) {
                return existing
            }
            resetCachedTinyVoca()
            TinyVocaOnnxRuntime.open(context).also { cachedTinyVoca = it }
        }

    @Suppress("TooGenericExceptionCaught")
    private fun resetCachedTinyVoca() {
        synchronized(tinyVocaLock) {
            val existing = cachedTinyVoca
            cachedTinyVoca = null
            try {
                existing?.close()
            } catch (_: Throwable) {
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch.
    private fun generateOmni(
        spoken: String,
        language: String,
        voice: String,
        onComplete: Runnable?,
        utteranceGeneration: Long,
    ) {
        if (utteranceGeneration != speechGeneration.get()) {
            postToMain(Runnable { utteranceFailedCleanup(utteranceGeneration) })
            return
        }
        val pcm = ByteArrayOutputStream()
        val format = intArrayOf(24_000, 1, 16)
        var error: String?
        try {
            host.engine().resetStop()
            if (utteranceGeneration != speechGeneration.get()) {
                host.engine().stop()
                postToMain(Runnable { utteranceFailedCleanup(utteranceGeneration) })
                return
            }
            error = host.engine().generateSpeech(
                host.modelHandle(),
                SpeechPrompt.tts(spoken, language, voice),
                SpeechOptions(language, voice, SpeechOptions.framesForText(spoken)),
                object : InferenceEngine.AudioSink {
                    override fun onAudioFormat(sampleRateHz: Int, channelCount: Int, bitsPerSample: Int) {
                        format[0] = sampleRateHz
                        format[1] = channelCount
                        format[2] = bitsPerSample
                    }

                    override fun onAudioPcm(interleavedLittleEndianPcm: ByteArray?) {
                        try {
                            pcm.write(interleavedLittleEndianPcm)
                        } catch (e: IOException) {
                            throw IllegalStateException(e)
                        }
                    }
                },
            )
        } catch (thrown: Throwable) {
            error = thrown.toString()
        }
        val audio = pcm.toByteArray()
        val fail = error
        postToMain(
            Runnable {
                finishPcm("omni", fail, audio, format, spoken, language, onComplete, utteranceGeneration)
            },
        )
    }

    private fun postToMain(runnable: Runnable) {
        val main = host.main()
        if (main != null) {
            main.post(runnable)
        } else {
            runnable.run()
        }
    }

    @Suppress("LongParameterList") // Preserves existing Java private signature.
    private fun finishPcm(
        path: String,
        fail: String?,
        audio: ByteArray,
        format: IntArray,
        spoken: String,
        language: String,
        onComplete: Runnable?,
        utteranceGeneration: Long,
    ) {
        if (utteranceGeneration != speechGeneration.get()) {
            utteranceFailedCleanup(utteranceGeneration)
            return
        }
        var failure = fail
        if (failure == null && audio.isNotEmpty()) {
            lastPath = path
            if (host.playback().play(audio, format[0], format[1], format[2])) {
                host.onPlaybackPolicy(true)
                host.onSpeechUi(false, "Playing reply")
                if (onComplete != null) {
                    pendingComplete = onComplete
                    pendingCompleteGeneration = utteranceGeneration
                } else {
                    pendingComplete = null
                }
                return
            }
            failure = "Could not start " + path + " speech playback"
        }
        fallbackSystem(spoken, language, failure, onComplete, utteranceGeneration)
    }

    @Suppress("LongParameterList")
    private fun fallbackSystem(
        spoken: String,
        language: String,
        omniFailure: String?,
        onComplete: Runnable?,
        utteranceGeneration: Long,
    ) {
        if (utteranceGeneration != speechGeneration.get()) {
            utteranceFailedCleanup(utteranceGeneration)
            return
        }
        lastPath = "system_tts"
        val tts = tts()
        if (tts == null) {
            host.onPlaybackPolicy(false)
            finishUtteranceFromBackground(onComplete, utteranceGeneration)
            return
        }
        val status = if (omniFailure == null) {
            "System voice (labelled TTS)"
        } else {
            "Omni speech unavailable — System voice (labelled TTS): " + omniFailure
        }
        tts.speak(
            spoken,
            language,
            object : LabeledSystemTts.Callback {
                override fun onStarted() {
                    if (utteranceGeneration == speechGeneration.get()) {
                        host.onSpeechUi(true, status)
                    }
                }

                override fun onFinished(path: String) {
                    if (utteranceGeneration == activeUtteranceGeneration) {
                        host.onSpeechUi(false, path)
                        host.onPlaybackPolicy(false)
                    }
                    finishUtteranceFromBackground(onComplete, utteranceGeneration)
                }

                override fun onError(message: String) {
                    if (utteranceGeneration == activeUtteranceGeneration) {
                        host.onSpeechUi(false, message)
                        host.onPlaybackPolicy(false)
                    }
                    finishUtteranceFromBackground(onComplete, utteranceGeneration)
                }
            },
        )
    }

    private fun tts(): LabeledSystemTts? {
        if (systemTts == null) {
            val app = host.app()
            if (app != null) systemTts = LabeledSystemTts(app)
        }
        return systemTts
    }

    private fun finishUtteranceFromBackground(onComplete: Runnable?, utteranceGeneration: Long) {
        if (utteranceGeneration == activeUtteranceGeneration) {
            busy.set(false)
        }
        val complete = onComplete
        if (complete != null && utteranceGeneration == speechGeneration.get()) {
            val gen = utteranceGeneration
            postToMain(
                Runnable {
                    if (gen == speechGeneration.get()) complete.run()
                    drainQueue()
                },
            )
            return
        }
        if (utteranceGeneration == activeUtteranceGeneration) {
            drainQueue()
        }
    }

    private fun utteranceFailedCleanup(utteranceGeneration: Long) {
        if (utteranceGeneration != activeUtteranceGeneration) return
        pendingComplete = null
        busy.set(false)
        drainQueue()
    }

    private fun drainQueue() {
        while (!busy.get()) {
            val next = speakQueue.peek()
            if (next == null) return
            if (!busy.compareAndSet(false, true)) continue
            val claimed = speakQueue.poll()
            if (claimed == null) {
                busy.set(false)
                return
            }
            beginSpeak(claimed.text, claimed.locale, claimed.onComplete, claimed.uiStatus)
            return
        }
    }

    companion object {
        @JvmStatic
        fun confirmSpokenPrompt(describe: String?, locale: Locale?): String {
            val pl = locale != null && "pl" == locale.language
            val tail = if (pl) " Tak czy nie?" else " Yes or no?"
            return describe + tail
        }
    }
}
