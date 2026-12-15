package com.notcherry.lfm3pocket

import java.util.Locale

/**
 * Decides the foreground-service notification and the unload/wake side effects.
 * All methods must be called on the owner thread (the thread that constructed this instance).
 * Android wiring serializes calls through [ModelRuntime]'s main-thread dispatcher.
 */
@Suppress("TooManyFunctions") // Mechanical conversion; preserves the Java surface.
class RuntimePolicy {
    private val ownerThread: Thread = Thread.currentThread()

    private fun checkOwner() {
        if (Thread.currentThread() !== ownerThread) {
            throw IllegalStateException(
                "RuntimePolicy called off owner thread: " + Thread.currentThread().name,
            )
        }
    }

    class Effects internal constructor(
        @JvmField val notice: RuntimeNotice?,
        @JvmField val wantService: Boolean,
        @JvmField val wantWake: Boolean,
        @JvmField val cancelTurn: Boolean,
        @JvmField val unloadModel: Boolean,
    )

    private var loading: Boolean = false
    private var modelLoaded: Boolean = false
    private var generating: Boolean = false
    private var synthesizing: Boolean = false
    private var playing: Boolean = false
    private var listening: Boolean = false
    private var keepLoaded: Boolean = true
    private var idleMinutes: Int = 0
    private var lockPreview: Boolean = false
    private var tokens: Int = 0
    private var maxTokens: Int = 1
    private var windowTokens: Int = 0
    private var windowStartMs: Long = -1L
    private var tokensPerSecond: Double = 0.0
    private var question: String = ""
    private var modelName: String = ""
    private var batteryLow: Boolean = false
    private var thermal: Int = 0
    private var unloadAfterTurn: Boolean = false
    private var refuseNewTurns: Boolean = false
    private var trimStrikesWhileGenerating: Int = 0
    private var consent: Boolean = false
    private var consentSafe: Boolean = false
    private var consentText: String = ""
    private var proposalId: String = ""
    private var idleDeadlineMs: Long = -1L
    private var voiceTalkAvailable: Boolean = false

    fun refuseNewTurns(): Boolean {
        checkOwner()
        return refuseNewTurns
    }

    fun modelLoaded(): Boolean {
        checkOwner()
        return modelLoaded
    }

    fun generating(): Boolean {
        checkOwner()
        return generating
    }

    fun reset() {
        checkOwner()
        loading = false
        modelLoaded = false
        generating = false
        synthesizing = false
        playing = false
        listening = false
        tokens = 0
        windowTokens = 0
        windowStartMs = -1L
        tokensPerSecond = 0.0
        question = ""
        modelName = ""
        batteryLow = false
        thermal = 0
        unloadAfterTurn = false
        refuseNewTurns = false
        trimStrikesWhileGenerating = 0
        consent = false
        consentSafe = false
        consentText = ""
        proposalId = ""
        idleDeadlineMs = -1L
        voiceTalkAvailable = false
    }

    fun onVoiceTalkAvailable(available: Boolean): Effects {
        checkOwner()
        voiceTalkAvailable = available
        return view(false, false)
    }

    @Suppress("ComplexCondition") // Mechanical conversion; preserves the Java condition.
    fun onSettings(keep: Boolean, idle: Int, preview: Boolean, nowMs: Long): Effects {
        checkOwner()
        keepLoaded = keep
        idleMinutes = if (idle == 15 || idle == 60) idle else 0
        lockPreview = preview
        if (modelLoaded && !generating && !busyAudio() && idleMinutes > 0 && idleDeadlineMs < 0L) {
            idleDeadlineMs = nowMs + idleMinutes * 60_000L
        }
        if (idleMinutes == 0) idleDeadlineMs = -1L
        return view(false, false)
    }

    fun onLoading(name: String?): Effects {
        checkOwner()
        loading = true
        if (name != null && name.isNotEmpty()) modelName = name
        return view(false, false)
    }

    fun onLoaded(name: String?, nowMs: Long): Effects {
        checkOwner()
        loading = false
        modelLoaded = true
        if (name != null && name.isNotEmpty()) modelName = name
        armIdle(nowMs)
        return view(false, false)
    }

    fun onLoadFailed(): Effects {
        checkOwner()
        loading = false
        return view(false, false)
    }

    fun onGenerationStarted(asked: String?, limit: Int, nowMs: Long): Effects {
        checkOwner()
        generating = true
        tokens = 0
        windowTokens = 0
        windowStartMs = nowMs
        tokensPerSecond = 0.0
        maxTokens = maxOf(1, limit)
        // Java String.trim() strips chars <= ' '; Kotlin trim() strips Unicode whitespace.
        question = asked?.trim { it <= ' ' } ?: ""
        idleDeadlineMs = -1L
        trimStrikesWhileGenerating = 0
        return view(false, false)
    }

    fun refreshRate(nowMs: Long): Effects {
        checkOwner()
        if (generating && windowStartMs >= 0L) {
            val elapsed = nowMs - windowStartMs
            if (elapsed >= 1000L && windowTokens > 0) {
                tokensPerSecond = windowTokens * 1000.0 / elapsed
                windowStartMs = nowMs
                windowTokens = 0
            }
        }
        return view(false, false)
    }

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    fun onTokens(count: Int, nowMs: Long): Effects {
        checkOwner()
        if (count <= 0 || !generating) return view(false, false)
        tokens += count
        if (windowStartMs < 0L) windowStartMs = nowMs
        windowTokens += count
        val elapsed = nowMs - windowStartMs
        if (elapsed >= 1000L) {
            tokensPerSecond = windowTokens * 1000.0 / elapsed
            windowStartMs = nowMs
            windowTokens = 0
        }
        return view(false, false)
    }

    fun onGenerationFinished(nowMs: Long): Effects {
        checkOwner()
        val was = generating
        generating = false
        trimStrikesWhileGenerating = 0
        if (was) armIdle(nowMs)
        return finishIfNeeded(nowMs)
    }

    fun onSpeechStarted(): Effects {
        checkOwner()
        synthesizing = true
        idleDeadlineMs = -1L
        return view(false, false)
    }

    fun onPlaybackStarted(): Effects {
        checkOwner()
        synthesizing = false
        playing = true
        return view(false, false)
    }

    fun onSpeechFinished(nowMs: Long): Effects {
        checkOwner()
        synthesizing = false
        playing = false
        if (modelLoaded) armIdle(nowMs)
        return finishIfNeeded(nowMs)
    }

    @Suppress("UNUSED_PARAMETER") // Status preserved from the Java signature.
    fun onListenStarted(status: String?): Effects {
        checkOwner()
        listening = true
        idleDeadlineMs = -1L
        return view(false, false)
    }

    fun onListenFinished(nowMs: Long): Effects {
        checkOwner()
        listening = false
        if (modelLoaded && !generating && !busyAudio()) armIdle(nowMs)
        return view(false, false)
    }

    fun onVoiceThinking(): Effects {
        checkOwner()
        idleDeadlineMs = -1L
        return view(false, false)
    }

    fun stopRequested(nowMs: Long): Effects {
        checkOwner()
        val cancel = generating || synthesizing || playing || listening
        generating = false
        synthesizing = false
        playing = false
        listening = false
        trimStrikesWhileGenerating = 0
        if (modelLoaded) armIdle(nowMs)
        val base = finishIfNeeded(nowMs)
        return Effects(
            base.notice,
            base.wantService,
            base.wantWake,
            cancel || base.cancelTurn,
            base.unloadModel,
        )
    }

    fun unloadRequested(): Effects {
        checkOwner()
        return drop(true)
    }

    @Suppress("ComplexCondition") // Mechanical conversion; preserves the Java condition.
    fun onClock(nowMs: Long): Effects {
        checkOwner()
        if (idleDeadlineMs >= 0L && nowMs >= idleDeadlineMs && modelLoaded && !generating &&
            !busyAudio() && !listening && !consent
        ) {
            return drop(false)
        }
        return view(false, false)
    }

    /** PowerManager thermal status ordinal: 0 none, 1 light, 2 moderate, 3 severe, 4+ critical. */
    @Suppress("ReturnCount", "UNUSED_PARAMETER")
    // Mechanical conversion; preserves Java guard returns and signature.
    fun onThermal(status: Int, nowMs: Long): Effects {
        checkOwner()
        thermal = status
        if (status < 3) {
            unloadAfterTurn = false
            refuseNewTurns = false
            return view(false, false)
        }
        if (status >= 4) {
            refuseNewTurns = true
            return drop(true)
        }
        refuseNewTurns = true
        unloadAfterTurn = true
        if (!generating && !busyAudio()) return drop(false)
        return view(false, false)
    }

    fun onBatteryLow(low: Boolean): Effects {
        checkOwner()
        batteryLow = low
        return view(false, false)
    }

    /** `complete` is TRIM_MEMORY_COMPLETE. Otherwise this is RUNNING_CRITICAL. */
    @Suppress("ReturnCount", "UNUSED_PARAMETER")
    // Mechanical conversion; preserves Java guard returns and signature.
    fun onTrim(complete: Boolean, nowMs: Long): Effects {
        checkOwner()
        if (!modelLoaded && !generating && !loading) return view(false, false)
        if (complete) return drop(true)
        if (generating || busyAudio()) {
            trimStrikesWhileGenerating++
            if (trimStrikesWhileGenerating >= 2) return drop(true)
            unloadAfterTurn = true
            return view(false, false)
        }
        return drop(false)
    }

    fun onConsent(id: String?, text: String?, safe: Boolean): Effects {
        checkOwner()
        consent = true
        proposalId = id ?: ""
        consentText = text ?: ""
        consentSafe = safe
        return view(false, false)
    }

    fun onConsentCleared(nowMs: Long): Effects {
        checkOwner()
        consent = false
        proposalId = ""
        consentText = ""
        consentSafe = false
        if (modelLoaded && !generating && !busyAudio()) armIdle(nowMs)
        return view(false, false)
    }

    @Suppress("UNUSED_PARAMETER") // Timestamp preserved from the Java signature.
    fun onKeepLoadedRelease(nowMs: Long): Effects {
        checkOwner()
        if (keepLoaded) return view(false, false)
        return drop(true)
    }

    @Suppress("UNUSED_PARAMETER") // Timestamp preserved from the Java signature.
    private fun finishIfNeeded(nowMs: Long): Effects {
        if (unloadAfterTurn && !generating && !busyAudio()) return drop(false)
        return view(false, false)
    }

    private fun drop(cancel: Boolean): Effects {
        loading = false
        modelLoaded = false
        generating = false
        synthesizing = false
        playing = false
        listening = false
        unloadAfterTurn = false
        idleDeadlineMs = -1L
        trimStrikesWhileGenerating = 0
        consent = false
        voiceTalkAvailable = false
        return Effects(RuntimeNotice.hidden(), false, false, cancel, true)
    }

    private fun armIdle(nowMs: Long) {
        idleDeadlineMs = if (idleMinutes > 0) nowMs + idleMinutes * 60_000L else -1L
    }

    private fun busyAudio(): Boolean = synthesizing || playing

    private fun view(cancel: Boolean, unload: Boolean): Effects {
        val wake = generating || synthesizing || playing || listening
        val service = loading || modelLoaded || generating || busyAudio() || listening || consent
        return Effects(notice(), service, wake, cancel, unload)
    }

    @Suppress("ComplexCondition", "CyclomaticComplexMethod", "LongMethod", "ReturnCount")
    // Mechanical conversion; preserves the Java notice selection flow.
    private fun notice(): RuntimeNotice {
        if (!loading && !modelLoaded && !generating && !busyAudio() && !listening && !consent) {
            return RuntimeNotice.hidden()
        }
        val warning = warning()
        if (listening) {
            var body = "Listening for a voice command…"
            if (warning.isNotEmpty()) body = body + "\n" + warning
            val talkEnabled = modelLoaded
            val actions: Array<RuntimeNotice.Action> = if (talkEnabled) {
                arrayOf(RuntimeNotice.Action.STOP, RuntimeNotice.Action.OPEN)
            } else {
                arrayOf(RuntimeNotice.Action.STOP, RuntimeNotice.Action.OPEN)
            }
            return RuntimeNotice.of(
                RuntimeNotice.Kind.LISTENING,
                "Listening",
                body,
                lockPreview,
                0,
                0,
                "",
                false,
                true,
                *actions,
            )
        }
        if (consent) {
            val fits = consentSafe && consentText.length <= 400
            var text = if (consentText.isEmpty()) "Review the Android action." else consentText
            if (warning.isNotEmpty()) text = text + "\n" + warning
            if (fits) {
                return RuntimeNotice.of(
                    RuntimeNotice.Kind.APPROVAL,
                    "Approval needed",
                    text,
                    false,
                    0,
                    0,
                    proposalId,
                    false,
                    RuntimeNotice.Action.APPROVE,
                    RuntimeNotice.Action.REJECT,
                    RuntimeNotice.Action.REVIEW,
                )
            }
            return RuntimeNotice.of(
                RuntimeNotice.Kind.APPROVAL,
                "Approval needed",
                text,
                false,
                0,
                0,
                proposalId,
                false,
                RuntimeNotice.Action.REVIEW,
                RuntimeNotice.Action.REJECT,
                RuntimeNotice.Action.OPEN,
            )
        }
        if (generating) {
            val rate = if (tokensPerSecond > 0.0) {
                String.format(Locale.US, "%.0f tok/s", tokensPerSecond)
            } else {
                "… tok/s"
            }
            var body = "$tokens / $maxTokens tokens · $rate"
            if (question.isNotEmpty()) body = clip(question, 80) + "\n" + body
            if (warning.isNotEmpty()) body = body + "\n" + warning
            val shown = minOf(tokens, maxTokens)
            return RuntimeNotice.of(
                RuntimeNotice.Kind.GENERATING,
                "Generating",
                body,
                lockPreview,
                shown,
                maxTokens,
                "",
                false,
                RuntimeNotice.Action.STOP,
                RuntimeNotice.Action.OPEN,
            )
        }
        if (busyAudio()) {
            var body = if (playing) "Playing the spoken reply" else "Generating the spoken reply"
            if (warning.isNotEmpty()) body = body + "\n" + warning
            return RuntimeNotice.of(
                RuntimeNotice.Kind.SPEAKING,
                "Speaking",
                body,
                lockPreview,
                0,
                0,
                "",
                playing,
                RuntimeNotice.Action.STOP,
                RuntimeNotice.Action.OPEN,
            )
        }
        if (loading && !modelLoaded) {
            var body = "Loading the model into memory"
            if (warning.isNotEmpty()) body = body + "\n" + warning
            return RuntimeNotice.of(
                RuntimeNotice.Kind.LOADING,
                "Loading model",
                body,
                false,
                0,
                0,
                "",
                false,
                RuntimeNotice.Action.OPEN,
            )
        }
        var body = "Model loaded · using memory"
        if (modelName.isNotEmpty()) body = body + "\n" + modelName
        if (idleMinutes > 0) body = body + "\nUnloads after $idleMinutes idle minutes"
        if (warning.isNotEmpty()) body = body + "\n" + warning
        if (voiceTalkAvailable) {
            return RuntimeNotice.of(
                RuntimeNotice.Kind.RESIDENT,
                "Model loaded",
                body,
                false,
                0,
                0,
                "",
                false,
                RuntimeNotice.Action.TALK,
                RuntimeNotice.Action.ASK,
                RuntimeNotice.Action.UNLOAD,
            )
        }
        return RuntimeNotice.of(
            RuntimeNotice.Kind.RESIDENT,
            "Model loaded",
            body,
            false,
            0,
            0,
            "",
            false,
            RuntimeNotice.Action.ASK,
            RuntimeNotice.Action.UNLOAD,
        )
    }

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    private fun warning(): String {
        val heat = when {
            thermal >= 4 -> "Phone is too hot"
            thermal >= 3 -> "Phone is very warm"
            thermal >= 2 -> "Phone is warm"
            else -> ""
        }
        val battery = if (batteryLow) "Battery low" else ""
        if (heat.isEmpty()) return battery
        if (battery.isEmpty()) return heat
        return "$heat · $battery"
    }

    companion object {
        private fun clip(value: String, max: Int): String {
            // Java String.trim() strips chars <= ' '; Kotlin trim() strips Unicode whitespace.
            val one = value.replace('\n', ' ').trim { it <= ' ' }
            return if (one.length <= max) one else one.substring(0, max - 1) + "…"
        }
    }
}
