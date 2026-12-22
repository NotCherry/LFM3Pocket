package com.notcherry.lfm3pocket

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Handler
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/**
 * Voice-action loop: listen → one-pass Omni audio-in or STT text → optional tool proposal → spoken confirm.
 * Heavy logic stays out of [MainActivity].
 */
@Suppress("TooManyFunctions") // Mechanical conversion; preserves existing Java API.
class VoiceActionRuntime internal constructor(
    private val callbacks: Callbacks,
    recordingDir: File,
    private val micPermission: BooleanSupplier,
    recordWorker: Executor,
    uiPoster: Consumer<Runnable>,
    recordingFactory: RecordingController.Factory?,
) : VoiceSpokenOutput.Host, AutoCloseable {
    @Suppress("TooManyFunctions") // Preserves existing VoiceActionRuntime.Callbacks delegation contract.
    interface Callbacks {
        fun modelHandle(): Long
        fun engine(): InferenceEngine
        fun playback(): PlaybackController?
        fun worker(): ExecutorService
        fun main(): Handler?
        fun app(): Context?
        fun modelPrefs(): SharedPreferences?
        fun toolCoordinator(): ToolCoordinator?
        fun isGenerating(): Boolean
        fun showConsent(proposalId: String?, describe: String?, safe: Boolean)
        fun clearConsent()
        fun resolveConsent(proposalId: String?, approve: Boolean)
        fun stopTurn()
        fun userLocale(): Locale?
        fun onVoiceStatus(): Consumer<String>
        fun policyListenStarted()
        fun policyListenFinished()
        fun policyVoiceThinking()
        fun policySpeechStarted()
        fun policyPlaybackStarted()
        fun policySpeechFinished()
        fun policyGenerationFinished()
    }

    // Initialization order mirrors the Java field initializers + constructor body:
    // timeout/cancellation/mode/pending state exist before `listen` can publish
    // listener callbacks, and `spoken` exists before `listen` is constructed.
    private val listenTimeout: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private val transcriptionCancelled = AtomicBoolean()

    @Volatile
    private var mode: Mode = Mode.IDLE

    @Volatile
    private var pendingConfirmId: String? = null

    @Volatile
    private var pendingConfirmDescribe: String? = null

    @Volatile
    private var pendingWav: File? = null

    private val spoken: VoiceSpokenOutput = VoiceSpokenOutput(this)

    @Suppress("UnsafeCast") // Mechanical conversion; preserves the Java cast of the application context.
    private val listen: VoiceListenSession = VoiceListenSession(
        recordingDir,
        recordingFactory ?: RecordingController.Factory {
            (callbacks.app() as Lfm3PocketApplication).newRecordingSource()
        },
        micPermission,
        recordWorker,
        uiPoster,
        listenTimeout,
        object : VoiceListenSession.Listener {
            @Suppress("ComplexCondition") // Mechanical conversion; preserves the Java condition.
            override fun changed(state: VoiceListenSession.State, message: String?) {
                if (state == VoiceListenSession.State.LISTENING) {
                    callbacks.policyListenStarted()
                } else if (state == VoiceListenSession.State.READY ||
                    state == VoiceListenSession.State.CANCELLED ||
                    state == VoiceListenSession.State.TIMEOUT ||
                    state == VoiceListenSession.State.ERROR
                ) {
                    callbacks.policyListenFinished()
                    if (mode == Mode.CONFIRM && state != VoiceListenSession.State.READY) {
                        rejectPendingConfirm()
                    }
                }
                if (state != VoiceListenSession.State.READY && state != VoiceListenSession.State.IDLE) {
                    callbacks.onVoiceStatus().accept(message ?: "")
                }
            }

            override fun wavReady(wav: File) {
                onWavReady(wav)
            }
        },
        VoiceListenLimits.MAX_ACTION_SAMPLES,
    )

    private enum class Mode { IDLE, COMMAND, CONFIRM }

    constructor(
        callbacks: Callbacks,
        recordingDir: File,
        micPermission: BooleanSupplier,
        recordWorker: Executor,
        uiPoster: Consumer<Runnable>,
    ) : this(callbacks, recordingDir, micPermission, recordWorker, uiPoster, null)

    fun isEnabled(): Boolean {
        val app = callbacks.app()
        if (app == null) {
            return VoiceAudioCapability.voiceActionsEnabled(callbacks.engine(), callbacks.modelHandle())
        }
        return VoiceAudioCapability.voiceActionsEnabled(app, callbacks.engine(), callbacks.modelHandle())
    }

    fun isListening(): Boolean = listen.state() == VoiceListenSession.State.LISTENING

    fun beginShadeTalk() {
        if (!prepareVoiceCommandStart()) return
        preemptForNewCommand("shade talk")
        mode = Mode.COMMAND
        listen.startTimed(VoiceListenLimits.TALK_TIMEOUT_MS)
    }

    /** TalkBack toggle: same 8 s cap as shade Talk. */
    fun beginAccessibilityTalk(): Boolean {
        if (!prepareVoiceCommandStart()) return false
        preemptForNewCommand("accessibility talk")
        mode = Mode.COMMAND
        return listen.startTimed(VoiceListenLimits.TALK_TIMEOUT_MS)
    }

    fun pttPressed(): Boolean {
        if (!prepareVoiceCommandStart()) return false
        preemptForNewCommand("ptt")
        mode = Mode.COMMAND
        return listen.startPtt()
    }

    /**
     * Shared gate for shade Talk, PTT, and accessibility Talk. Publishes a user-visible
     * status when microphone permission or an in-flight chat reply blocks voice capture.
     */
    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    private fun prepareVoiceCommandStart(): Boolean {
        if (callbacks.modelHandle() == 0L) return false
        if (!micPermission.asBoolean) {
            publishMicRequiredStatus()
            return false
        }
        if (callbacks.isGenerating()) {
            publishReplyRunningStatus()
            return false
        }
        if (!isEnabled()) {
            callbacks.onVoiceStatus().accept(disabledReason())
            return false
        }
        return true
    }

    private fun publishMicRequiredStatus() {
        val app = callbacks.app()
        val message = if (app == null) {
            "Microphone permission is required for Talk."
        } else {
            app.getString(R.string.voice_mic_required)
        }
        callbacks.onVoiceStatus().accept(message)
    }

    private fun publishReplyRunningStatus() {
        val app = callbacks.app()
        val message = if (app == null) {
            "Finish the current reply before using Talk."
        } else {
            app.getString(R.string.voice_talk_reply_running)
        }
        callbacks.onVoiceStatus().accept(message)
    }

    fun pttReleased() {
        if (listen.state() == VoiceListenSession.State.LISTENING) listen.stopPtt()
    }

    fun cancelAll(reason: String?) {
        transcriptionCancelled.set(true)
        spoken.stop()
        listen.cancel(reason)
        if (mode == Mode.CONFIRM) rejectPendingConfirm()
        mode = Mode.IDLE
        deletePending()
    }

    @JvmName("onPlaybackIdle")
    internal fun onPlaybackIdle() {
        spoken.onPlaybackIdle()
    }

    private fun preemptForNewCommand(reason: String) {
        transcriptionCancelled.set(true)
        val id = pendingConfirmId
        pendingConfirmId = null
        pendingConfirmDescribe = null
        if (id != null) {
            callbacks.resolveConsent(id, false)
            callbacks.clearConsent()
        }
        spoken.stop()
        listen.cancel(reason)
        deletePending()
        transcriptionCancelled.set(false)
    }

    private fun rejectPendingConfirm() {
        val id = pendingConfirmId ?: return
        spoken.invalidateDeferredCompletions()
        pendingConfirmId = null
        pendingConfirmDescribe = null
        mode = Mode.IDLE
        callbacks.resolveConsent(id, false)
        callbacks.clearConsent()
    }

    @JvmName("listenSessionForTests")
    internal fun listenSessionForTests(): VoiceListenSession = listen

    @JvmName("onWavReady")
    internal fun onWavReady(wav: File?) {
        if (wav == null || !wav.isFile) return
        pendingWav = wav
        if (mode == Mode.CONFIRM) {
            callbacks.worker().execute { runConfirmPass() }
        } else {
            callbacks.policyVoiceThinking()
            val app = callbacks.app()
            callbacks.onVoiceStatus().accept(
                if (app == null) {
                    "Thinking…"
                } else {
                    app.getString(
                        if (usesSttInput()) {
                            R.string.speech_input_transcribing
                        } else {
                            R.string.voice_thinking
                        },
                    )
                },
            )
            callbacks.worker().execute { runCommandPass() }
        }
    }

    private fun runCommandPass() {
        val wav = pendingWav
        pendingWav = null
        if (wav == null) return
        try {
            maybeTrim(wav)
            if (usesSttInput()) {
                runSttCommandPass(wav)
                return
            }
            val prompt = VoiceToolPromptCard.onePassAudioPrompt(
                callbacks.userLocale(),
                currentCapabilities(),
                callbacks.app()?.let { AppLanguage.replyDirective(it) },
            )
            val reply = StringBuilder()
            callbacks.engine().resetStop()
            val err = callbacks.engine().generateWithMedia(
                callbacks.modelHandle(),
                prompt,
                arrayOf<String?>(wav.absolutePath),
                512,
                // String.valueOf semantics: a null token appends "null", as StringBuilder.append did in Java.
                InferenceEngine.TokenSink { piece -> reply.append(piece.toString()) },
            )
            handleAssistantReply(reply.toString(), err)
        } finally {
            wav.delete()
            callbacks.main()?.post { callbacks.policyGenerationFinished() }
        }
    }

    private fun runSttCommandPass(wav: File) {
        val result = transcribeWav(wav)
        if (!result.isOk()) {
            surfaceSttFailure(result)
            return
        }
        val prompt = VoiceToolPromptCard.onePassTextPrompt(
                callbacks.userLocale(),
                result.text,
                currentCapabilities(),
                callbacks.app()?.let { AppLanguage.replyDirective(it) },
            )
        val reply = StringBuilder()
        callbacks.engine().resetStop()
        val err = callbacks.engine().generate(
            callbacks.modelHandle(),
            prompt,
            null,
            512,
            InferenceEngine.TokenSink { piece -> reply.append(piece.toString()) },
        )
        handleAssistantReply(reply.toString(), err)
    }

    @Suppress("ReturnCount", "SwallowedException") // Mechanical conversion; preserves Java fallback.
    private fun currentCapabilities(): LfmToolCatalog.Capabilities {
        val app = callbacks.app() ?: return LfmToolCatalog.Capabilities.offlineDefaults()
        return try {
            val prefs = RuntimePreferences(app)
            val webReady = SearchConfig.fromPreferences(prefs.raw()).isReady()
            val weatherReady = prefs.networkToolsEnabled()
            val calRead = app.checkSelfPermission(Manifest.permission.READ_CALENDAR) ==
                PackageManager.PERMISSION_GRANTED
            val pickedId = prefs.calendarWriteId()
            val calWrite = calRead &&
                app.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) ==
                PackageManager.PERMISSION_GRANTED &&
                // Java String.trim() semantics (chars <= ' '), not Kotlin's Unicode trim.
                pickedId.trim { it <= ' ' }.isNotEmpty()
            val notifReady = AndroidPermissionGate.isNotificationListenerComponentDeclared(app) &&
                prefs.notificationAccessEnabled() &&
                prefs.notificationAllowlist().isNotEmpty()
            LfmToolCatalog.Capabilities(
                webReady,
                weatherReady,
                calRead,
                calWrite,
                prefs.calendarWriteLabel(),
                notifReady,
            )
        } catch (ignored: RuntimeException) {
            LfmToolCatalog.Capabilities.offlineDefaults()
        }
    }

    private fun handleAssistantReply(rawAssistant: String, err: String?) {
        val assistant = ThinkingSanitizer.clean(rawAssistant).answer
        if (err != null && assistant.isEmpty()) {
            speakStatus(err)
            return
        }
        val outcome = ModelToolBridge.proposeFromAssistant(
            ToolRegistry(),
            callbacks.toolCoordinator(),
            assistant,
        )
        val proposal = outcome?.proposal
        if (outcome != null && outcome.status == "PENDING_CONFIRMATION" && proposal != null) {
            beginVoiceConfirm(proposal)
            return
        }
        val visible = ModelToolBridge.stripToolCallMarkup(assistant)
        val toSpeak = if (visible.isEmpty()) err ?: "No reply." else visible
        spoken.speakExact(toSpeak, callbacks.userLocale(), null)
    }

    @Suppress("SwallowedException", "EmptyCatchBlock") // Mechanical conversion; label lookup is best-effort.
    private fun beginVoiceConfirm(proposal: ToolCoordinator.Proposal) {
        pendingConfirmId = proposal.id
        var pickedLabel = ""
        val app = callbacks.app()
        if (app != null) {
            try {
                pickedLabel = RuntimePreferences(app).calendarWriteLabel()
            } catch (ignored: RuntimeException) {
                // Best-effort label only; the confirm prompt still proceeds without it.
            }
        }
        pendingConfirmDescribe = ToolCoordinator.formatForDisplay(proposal.request, pickedLabel)
        mode = Mode.CONFIRM
        callbacks.showConsent(proposal.id, pendingConfirmDescribe, proposal.risk == ToolCoordinator.Risk.SAFE)
        val prompt = VoiceSpokenOutput.confirmSpokenPrompt(pendingConfirmDescribe, callbacks.userLocale())
        val armGeneration = spoken.currentSpeechGeneration()
        val confirmId = proposal.id
        spoken.speakExact(
            prompt,
            callbacks.userLocale(),
            Runnable {
                if (spoken.currentSpeechGeneration() != armGeneration) return@Runnable
                if (confirmId != pendingConfirmId || mode != Mode.CONFIRM) return@Runnable
                listen.cancel("arming confirm")
                listen.startTimed(VoiceListenLimits.MAX_CONFIRM_SECONDS * 1000)
            },
        )
    }

    @Suppress("ReturnCount", "LongMethod") // Mechanical conversion; preserves Java guard returns and method shape.
    private fun runConfirmPass() {
        val wav = pendingWav
        pendingWav = null
        if (wav == null || pendingConfirmId == null) {
            wav?.delete()
            return
        }
        try {
            spoken.invalidateDeferredCompletions()
            maybeTrim(wav)
            var err: String? = null
            val decision: VoiceConfirmLexicon.Decision
            if (usesSttInput()) {
                val result = transcribeWav(wav)
                if (result.status == SttResult.Status.CANCELLED) {
                    rejectPendingConfirm()
                    return
                }
                if (!result.isOk()) {
                    val message = result.message.ifEmpty { "stt failed" }
                    rejectPendingConfirm()
                    callbacks.onVoiceStatus().accept(message)
                    return
                }
                decision = VoiceConfirmLexicon.matchTranscript(result.text)
            } else {
                val recognized = StringBuilder()
                callbacks.engine().resetStop()
                err = callbacks.engine().generateWithMedia(
                    callbacks.modelHandle(),
                    VoiceToolPromptCard.confirmAsrPrompt(),
                    arrayOf<String?>(wav.absolutePath),
                    64,
                    InferenceEngine.TokenSink { piece -> recognized.append(piece.toString()) },
                )
                // Authorization must fail closed: partial output from a failed/cancelled decode
                // is not a valid confirmation, even if it happens to contain "yes" or "tak".
                // Java String.isBlank() semantics (Character.isWhitespace), not Kotlin's isBlank.
                if (err != null && err.any { !Character.isWhitespace(it) }) {
                    rejectPendingConfirm()
                    callbacks.onVoiceStatus().accept(err)
                    return
                }
                val transcript = ThinkingSanitizer.clean(recognized.toString()).answer
                decision = VoiceConfirmLexicon.matchTranscript(transcript)
            }
            val id = pendingConfirmId
            pendingConfirmId = null
            pendingConfirmDescribe = null
            mode = Mode.IDLE
            if (decision == VoiceConfirmLexicon.Decision.APPROVE) {
                callbacks.resolveConsent(id, true)
                spoken.speakExact(
                    if (userLocaleIsPolish()) "Zatwierdzono." else "Approved.",
                    callbacks.userLocale(),
                    null,
                )
            } else {
                callbacks.resolveConsent(id, false)
                spoken.speakExact(
                    if (err != null) {
                        if (userLocaleIsPolish()) "Nie udało się potwierdzić." else "Confirmation failed."
                    } else {
                        if (userLocaleIsPolish()) "Anulowano." else "Cancelled."
                    },
                    callbacks.userLocale(),
                    null,
                )
            }
            callbacks.clearConsent()
        } finally {
            wav.delete()
            mode = Mode.IDLE
        }
    }

    private fun userLocaleIsPolish(): Boolean =
        requireNotNull(callbacks.userLocale()).language.startsWith("pl")

    private fun transcribeWav(wav: File): SttResult {
        val app = callbacks.app() ?: return SttResult.unavailable("Speech input is unavailable")
        transcriptionCancelled.set(false)
        return SpeechInputProviders.current(app).transcribe(app, wav, transcriptionCancelled)
    }

    private fun surfaceSttFailure(result: SttResult?) {
        val app = callbacks.app()
        if (app == null) {
            speakStatus(result?.message ?: "Speech transcription failed")
            return
        }
        val message: String
        if (result == null) {
            message = app.getString(R.string.speech_input_transcript_failed, "unknown error")
        } else if (result.status == SttResult.Status.EMPTY) {
            message = result.message.ifEmpty { app.getString(R.string.speech_input_transcript_empty) }
        } else if (result.status == SttResult.Status.CANCELLED) {
            return
        } else {
            val detail = result.message.ifEmpty { "unknown error" }
            message = app.getString(R.string.speech_input_transcript_failed, detail)
        }
        callbacks.onVoiceStatus().accept(message)
        speakStatus(message)
    }

    @JvmName("usesSttInput")
    internal fun usesSttInput(): Boolean {
        val app = callbacks.app()
        return app != null && SpeechInputProviders.usesSttTextPipeline(app)
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException") // Mechanical conversion; preserves Java catch.
    private fun maybeTrim(wav: File) {
        try {
            val raw = Files.readAllBytes(wav.toPath())
            val trimmed = VoiceSilenceTrim.trimWav(raw, 400)
            if (trimmed != null && trimmed !== raw && trimmed.size > 44) {
                Files.write(wav.toPath(), trimmed)
            }
        } catch (ignored: Exception) {
            // Trimming is optional; never fail the turn.
        }
    }

    private fun speakStatus(text: String) {
        spoken.speakExact(text, callbacks.userLocale(), null)
    }

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    @JvmName("disabledReason")
    internal fun disabledReason(): String {
        if (callbacks.modelHandle() == 0L) return "Load a model first."
        val app = callbacks.app()
        if (app != null) {
            val reason = VoiceAudioCapability.disabledReason(app, callbacks.engine(), callbacks.modelHandle())
            if (reason.isNotEmpty()) return reason
        }
        return app?.getString(R.string.voice_no_audio_model) ?: "This model cannot hear audio"
    }

    private fun deletePending() {
        if (pendingWav != null) {
            pendingWav?.delete()
            pendingWav = null
        }
    }

    override fun close() {
        cancelAll("Closed")
        spoken.close()
        listen.close()
        listenTimeout.shutdownNow()
    }

    override fun modelHandle(): Long = callbacks.modelHandle()

    override fun engine(): InferenceEngine = callbacks.engine()

    override fun playback(): PlaybackController = requireNotNull(callbacks.playback())

    override fun worker(): Executor = callbacks.worker()

    override fun main(): Handler? = callbacks.main()

    override fun app(): Context? = callbacks.app()

    override fun onSpeechUi(active: Boolean, status: String) {
        callbacks.onVoiceStatus().accept(status)
    }

    override fun onPlaybackPolicy(playing: Boolean) {
        if (playing) callbacks.policyPlaybackStarted() else callbacks.policySpeechFinished()
    }

    override fun policySpeechStarted() {
        callbacks.policySpeechStarted()
    }
}
