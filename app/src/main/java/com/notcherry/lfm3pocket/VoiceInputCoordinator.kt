package com.notcherry.lfm3pocket

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import java.io.File
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Coordinates tap-to-record voice input (Cactus Whistle STT or Omni audio attachment),
 * spoken reply playback, and system-assistant voice-session bootstrap outside
 * [MainActivity] (#322).
 */
internal class VoiceInputCoordinator(private val deps: Deps) {
    // Fields stay @JvmField inside the internal class (CalendarPickerHelper.Deps precedent);
    // the internal outer class is what restricts module visibility, as package-private did.
    class Deps(
        @JvmField val activity: Activity,
        @JvmField val runtime: ModelRuntime?,
        @JvmField val playbackController: PlaybackController,
        @JvmField val mainHandler: Handler,
        @JvmField val preferences: Supplier<SharedPreferences>,
        @JvmField val chatPanel: Supplier<ChatPanel?>,
        @JvmField val isDestroyed: BooleanSupplier,
        @JvmField val isForeground: BooleanSupplier,
        @JvmField val isBusy: BooleanSupplier,
        @JvmField val isGenerating: BooleanSupplier,
        @JvmField val isSpeaking: BooleanSupplier,
        @JvmField val isSettingsLoaded: BooleanSupplier,
        @JvmField val lastAssistantReply: Supplier<String>,
        @JvmField val setBusy: Consumer<Boolean>,
        @JvmField val setSpeaking: Consumer<Boolean>,
        @JvmField val recomputeBusy: Runnable,
        @JvmField val setChatStatus: Consumer<CharSequence>,
        @JvmField val onAudioAttachmentRecorded: Consumer<File>,
        @JvmField val sendText: Consumer<String>,
        @JvmField val requestAudioPermission: Runnable,
        @JvmField val updateControls: Runnable,
    )

    private val audioWorker: ExecutorService = Executors.newSingleThreadExecutor()
    private val voiceSttCancelled = AtomicBoolean()

    @Volatile
    private var lastAnnouncedListening: String? = null
    private var transcribingVoiceInput: Boolean = false

    /** Next STT transcript goes to the voice-capture card, not the chat. */
    @Volatile
    private var captureNextTranscript: Boolean = false
    private var pendingAssistantVoiceSession: Boolean = false
    private var microphoneRequested: Boolean = false

    private val recordingController: RecordingController

    init {
        val app = deps.activity.application as Lfm3PocketApplication
        recordingController = RecordingController(
            File(deps.activity.cacheDir, "recordings"),
            RecordingController.Factory { app.newRecordingSource() },
            BooleanSupplier { app.hasMicrophonePermission() },
            audioWorker,
            Consumer { runnable: Runnable -> deps.mainHandler.post(runnable) },
            RecordingController.Listener { _, message, completed ->
                if (deps.isDestroyed.asBoolean) {
                    if (completed != null) completed.delete()
                    return@Listener
                }
                if (completed != null && SpeechInputProviders.usesSttTextPipeline(deps.activity)) {
                    handleCompletedRecordingAsStt(completed)
                    return@Listener
                }
                deps.recomputeBusy.run()
                deps.setChatStatus.accept(message)
                if (completed != null) deps.onAudioAttachmentRecorded.accept(completed)
                deps.updateControls.run()
            },
        )
    }

    // @JvmName keeps the exact JVM name: internal members are otherwise
    // name-mangled, which would break the Java MainActivity callers.
    /** Mic icon in the composer pill (ChatShellSection.bindVoiceToggle). */
    @JvmName("onRecordClicked")
    internal fun onRecordClicked() {
        val runtime = deps.runtime
        if (runtime != null && runtime.voice().isListening()) {
            runtime.voice().pttReleased()
            return
        }
        toggleRecording()
    }

    @JvmName("recordingActive")
    internal fun recordingActive(): Boolean {
        val state = recordingController.state()
        return state == RecordingController.State.STARTING ||
            state == RecordingController.State.RECORDING ||
            state == RecordingController.State.STOPPING
    }

    @JvmName("playbackActive")
    internal fun playbackActive(): Boolean {
        val state = deps.playbackController.state()
        return state == PlaybackController.State.STARTING ||
            state == PlaybackController.State.PLAYING ||
            state == PlaybackController.State.STOPPING
    }

    @JvmName("isTranscribing")
    internal fun isTranscribing(): Boolean = transcribingVoiceInput

    @JvmName("cancelAllOnClear")
    internal fun cancelAllOnClear() {
        captureNextTranscript = false
        voiceSttCancelled.set(true)
        transcribingVoiceInput = false
        if (recordingActive()) recordingController.cancel()
    }

    @JvmName("stopActiveWorkIfHandling")
    internal fun stopActiveWorkIfHandling(): Boolean {
        if (transcribingVoiceInput) {
            voiceSttCancelled.set(true)
            transcribingVoiceInput = false
            deps.setBusy.accept(false)
            deps.setChatStatus.accept(deps.activity.getString(R.string.status_speech_transcription_cancelled))
            deps.updateControls.run()
            return true
        }
        if (recordingActive()) {
            recordingController.stop()
            return true
        }
        return false
    }

    /**
     * Paints the mic icon in the pill and the Speak reply action under
     * the last answer (#567). [hasSpokenTarget] keeps Speak contextual:
     * visible only when a reply exists or speech is active.
     */
    @JvmName("paintVoiceControls")
    internal fun paintVoiceControls(
        voiceUiStatus: String?,
        chatPanel: ChatPanel?,
        hasSpokenTarget: Boolean,
    ) {
        val busy = deps.isBusy.asBoolean
        val speaking = deps.isSpeaking.asBoolean
        paintRecordIcon(busy, voiceUiStatus, chatPanel)
        val playbackBusy = playbackActive() || speaking
        val speakLabel = when {
            deps.playbackController.state() == PlaybackController.State.STOPPING ->
                deps.activity.getString(R.string.stopping_speech)
            playbackBusy -> deps.activity.getString(R.string.stop_speech)
            else -> deps.activity.getString(R.string.speak_reply)
        }
        val runtime = deps.runtime
        val modelReady = runtime != null && runtime.handle() != 0L && !runtime.isUnloading()
        // Java String.isBlank() uses Character.isWhitespace; Kotlin isBlank() also
        // treats other Unicode whitespace as blank, so keep the Java semantics.
        val canSpeakReply = !deps.lastAssistantReply.get().all { Character.isWhitespace(it) } &&
            ((modelReady && deps.isSettingsLoaded.asBoolean) || canSpeakWithoutOmniModel())
        chatPanel?.setSpeakState(
            visible = hasSpokenTarget,
            enabled = (!busy || playbackBusy) && (playbackBusy || canSpeakReply),
            label = speakLabel,
        )
    }

    /** Mic icon in the composer pill: label, enabled, active, listening announce. */
    private fun paintRecordIcon(busy: Boolean, voiceUiStatus: String?, chatPanel: ChatPanel?) {
        val capture = recordingController.state()
        val runtime = deps.runtime
        val voiceListening = runtime != null && runtime.voice().isEnabled() &&
            runtime.voice().isListening()
        val recordLabel = when {
            capture == RecordingController.State.STOPPING ->
                deps.activity.getString(R.string.finishing)
            voiceListening -> deps.activity.getString(R.string.voice_listening)
            recordingActive() -> deps.activity.getString(R.string.stop_recording)
            else -> deps.activity.getString(R.string.voice_input)
        }
        announceListening(voiceListening, voiceUiStatus, chatPanel)
        chatPanel?.setVoiceState(
            label = recordLabel,
            enabled = capture != RecordingController.State.STOPPING &&
                (!busy || recordingActive() || voiceListening),
            active = recordingActive() || voiceListening,
        )
    }

    private fun announceListening(listening: Boolean, voiceUiStatus: String?, chatPanel: ChatPanel?) {
        if (!listening) {
            lastAnnouncedListening = null
            return
        }
        val localizedListening = deps.activity.getString(R.string.voice_listening)
        val localizedStem = localizedListening.trimEnd('…', '.', ' ').lowercase(Locale.getDefault())
        val rawStatus = voiceUiStatus?.takeIf { it.isNotEmpty() }
        val description = when {
            rawStatus == null -> localizedListening
            rawStatus.equals("Listening…", ignoreCase = true) -> localizedListening
            rawStatus.equals("Finishing listening…", ignoreCase = true) ->
                deps.activity.getString(R.string.finishing)
            rawStatus.equals(localizedListening, ignoreCase = true) -> rawStatus
            localizedStem.isNotEmpty() &&
                rawStatus.lowercase(Locale.getDefault()).contains(localizedStem) -> rawStatus
            else -> localizedListening
        }
        if (description != lastAnnouncedListening) {
            lastAnnouncedListening = description
            chatPanel?.announceForAccessibility(description)
        }
    }

    @JvmName("toggleRecording")
    internal fun toggleRecording() {
        if (recordingActive()) {
            recordingController.stop()
            return
        }
        if (deps.isBusy.asBoolean || !deps.isForeground.asBoolean) return
        if (!ensureSttInputReadyIfSelected()) return
        if (!(deps.activity.application as Lfm3PocketApplication).hasMicrophonePermission()) {
            microphoneRequested = true
            deps.requestAudioPermission.run()
            return
        }
        voiceSttCancelled.set(false)
        recordingController.start()
    }

    /**
     * Voice capture entry (recipe card): record with the existing offline
     * STT pipeline, then hand the transcript to the Approve/Reject capture
     * card. Needs the STT text pipeline — Omni audio attachments have no
     * transcript to classify, so that mode gets an honest status instead.
     * Nothing records in the background: this is the same tap-to-record
     * flow as voice input, stopped by the user's tap on Stop.
     */
    @JvmName("startVoiceCapture")
    internal fun startVoiceCapture() {
        when {
            recordingActive() || deps.isBusy.asBoolean || !deps.isForeground.asBoolean -> Unit
            !SpeechInputProviders.usesSttTextPipeline(deps.activity) ->
                deps.setChatStatus.accept(deps.activity.getString(R.string.voice_capture_needs_stt))
            ensureSttInputReadyIfSelected() -> {
                captureNextTranscript = true
                if (!(deps.activity.application as Lfm3PocketApplication).hasMicrophonePermission()) {
                    microphoneRequested = true
                    deps.requestAudioPermission.run()
                } else {
                    voiceSttCancelled.set(false)
                    deps.setChatStatus.accept(deps.activity.getString(R.string.voice_capture_started))
                    recordingController.start()
                    deps.updateControls.run()
                }
            }
            else -> Unit
        }
    }

    @JvmName("toggleSpokenReply")
    internal fun toggleSpokenReply() {
        val reply = deps.lastAssistantReply.get()
        val runtime = deps.runtime
        if (playbackActive() || deps.isSpeaking.asBoolean) {
            // Java dereferenced deps.runtime unchecked here (NPE when null); preserve that.
            if (runtime == null) throw NullPointerException()
            runtime.stopSpeech()
            return
        }
        if (deps.isBusy.asBoolean || !deps.isForeground.asBoolean ||
            reply.all { Character.isWhitespace(it) }
        ) {
            return
        }
        val handle = if (runtime == null) 0L else runtime.handle()
        val unloading = runtime != null && runtime.isUnloading()
        if ((handle == 0L || unloading) && !canSpeakWithoutOmniModel()) return
        deps.setBusy.accept(true)
        deps.setSpeaking.accept(true)
        deps.updateControls.run()
        if (runtime == null) throw NullPointerException()
        runtime.speak(reply)
    }

    @JvmName("consumeAssistantVoiceSessionIntent")
    internal fun consumeAssistantVoiceSessionIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        if (intent.getBooleanExtra(MainActivity.EXTRA_ASSISTANT_VOICE_SESSION, false)) {
            pendingAssistantVoiceSession = true
            intent.removeExtra(MainActivity.EXTRA_ASSISTANT_VOICE_SESSION)
            return true
        }
        return false
    }

    @JvmName("maybeStartPendingAssistantVoiceSession")
    internal fun maybeStartPendingAssistantVoiceSession() {
        if (!pendingAssistantVoiceSession || deps.isDestroyed.asBoolean) return
        val runtime = deps.runtime
        if (runtime == null || runtime.isGenerating) return
        if (runtime.handle() == 0L) {
            val model = deps.preferences.get().getString("model", "")
            if (!deps.isBusy.asBoolean && (model == null || model.isEmpty())) {
                pendingAssistantVoiceSession = false
                deps.setChatStatus.accept(
                    deps.activity.getString(R.string.assistant_voice_needs_model),
                )
                deps.updateControls.run()
            }
            return
        }
        if (!runtime.voice().isEnabled()) {
            pendingAssistantVoiceSession = false
            deps.setChatStatus.accept(runtime.voice().disabledReason())
            deps.updateControls.run()
            return
        }
        if (!(deps.activity.application as Lfm3PocketApplication).hasMicrophonePermission()) {
            microphoneRequested = true
            deps.requestAudioPermission.run()
            return
        }
        pendingAssistantVoiceSession = false
        runtime.voice().beginShadeTalk()
        deps.updateControls.run()
    }

    @JvmName("onAudioPermissionResult")
    internal fun onAudioPermissionResult(granted: Boolean) {
        if (!microphoneRequested) return
        microphoneRequested = false
        if (granted && pendingAssistantVoiceSession) {
            maybeStartPendingAssistantVoiceSession()
            return
        }
        if (granted && deps.isForeground.asBoolean &&
            !deps.isDestroyed.asBoolean && !deps.isBusy.asBoolean
        ) {
            if (ensureSttInputReadyIfSelected()) recordingController.start()
        } else {
            captureNextTranscript = false
            deps.setChatStatus.accept(deps.activity.getString(R.string.status_microphone_access_needed))
        }
        if (!granted) pendingAssistantVoiceSession = false
    }

    @JvmName("onStop")
    internal fun onStop() {
        captureNextTranscript = false
        voiceSttCancelled.set(true)
        if (recordingActive()) recordingController.cancel()
    }

    @JvmName("onDestroy")
    internal fun onDestroy() {
        recordingController.close()
        audioWorker.shutdown()
    }

    private fun ensureSttInputReadyIfSelected(): Boolean {
        if (!SpeechInputProviders.usesSttTextPipeline(deps.activity)) return true
        val mode = RuntimePreferences(deps.activity).speechInputMode()
        val availability = SpeechInputProviders.current(deps.activity).availability(deps.activity)
        if (availability.available) return true
        val missingRes = if (mode == SpeechInputMode.TSTT_STT) {
            R.string.speech_input_tstt_status_missing
        } else {
            R.string.speech_input_cactus_status_missing
        }
        val unavailRes = if (mode == SpeechInputMode.TSTT_STT) {
            R.string.speech_input_tstt_unavailable
        } else {
            R.string.speech_input_cactus_unavailable
        }
        // SttAvailability.message is non-null by construction (null coalesced to "").
        val detail = if (availability.message.isEmpty()) {
            deps.activity.getString(missingRes)
        } else {
            availability.message
        }
        deps.setChatStatus.accept(deps.activity.getString(unavailRes, detail))
        return false
    }

    private fun handleCompletedRecordingAsStt(wav: File?) {
        if (wav == null || !wav.isFile) return
        val recording = wav
        voiceSttCancelled.set(false)
        transcribingVoiceInput = true
        deps.setBusy.accept(true)
        deps.setChatStatus.accept(deps.activity.getString(R.string.speech_input_transcribing))
        deps.updateControls.run()
        audioWorker.execute {
            var result: SttResult
            try {
                result = SpeechInputProviders.current(deps.activity)
                    .transcribe(deps.activity, recording, voiceSttCancelled)
            } catch (t: Throwable) {
                result = SttResult.error(t.message ?: t.toString())
            } finally {
                recording.delete()
            }
            val stt: SttResult? = result
            deps.mainHandler.post {
                transcribingVoiceInput = false
                if (deps.isDestroyed.asBoolean) return@post
                deps.recomputeBusy.run()
                if (stt == null || stt.status == SttResult.Status.CANCELLED ||
                    voiceSttCancelled.get()
                ) {
                    deps.setChatStatus.accept(deps.activity.getString(R.string.status_speech_transcription_cancelled))
                    deps.updateControls.run()
                    return@post
                }
                if (!stt.isOk()) {
                    if (stt.status == SttResult.Status.EMPTY) {
                        val msg = if (stt.message.isEmpty()) {
                            deps.activity.getString(R.string.speech_input_transcript_empty)
                        } else {
                            stt.message
                        }
                        deps.setChatStatus.accept(msg)
                    } else {
                        val detail = if (stt.message.isEmpty()) "unknown error" else stt.message
                        deps.setChatStatus.accept(
                            deps.activity.getString(R.string.speech_input_transcript_failed, detail),
                        )
                    }
                    deps.updateControls.run()
                    return@post
                }
                deps.updateControls.run()
                if (captureNextTranscript) {
                    captureNextTranscript = false
                    VoiceCaptureDialog.show(deps.activity, stt.text) { status ->
                        deps.setChatStatus.accept(status)
                    }
                    return@post
                }
                val runtime = deps.runtime
                val handle = if (runtime == null) 0L else runtime.handle()
                val unloading = runtime != null && runtime.isUnloading()
                if (handle == 0L || unloading || !deps.isSettingsLoaded.asBoolean ||
                    deps.isBusy.asBoolean
                ) {
                    val panel = deps.chatPanel.get()
                    if (panel != null) panel.setDraft(stt.text)
                    deps.setChatStatus.accept(
                        deps.activity.getString(R.string.speech_input_transcribed_draft),
                    )
                    return@post
                }
                // Route recognized text into the existing text/inference pipeline (same as typed text).
                deps.sendText.accept(stt.text)
            }
        }
    }

    private fun canSpeakWithoutOmniModel(): Boolean =
        RuntimePreferences(deps.activity).tinyVocaEnglishTtsEnabled()
}
