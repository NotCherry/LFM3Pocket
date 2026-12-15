package com.notcherry.lfm3pocket

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.function.Consumer

/** Explicit delegation from [VoiceActionRuntime] into [ModelRuntime] (no self-recursion). */
@Suppress("TooManyFunctions") // Preserves existing VoiceActionRuntime.Callbacks delegation contract during Stage 1.
class ModelRuntimeVoiceCallbacks(private val host: Host) : VoiceActionRuntime.Callbacks {
    @Suppress("TooManyFunctions")
    interface Host {
        fun modelHandle(): Long
        fun engine(): InferenceEngine
        fun playback(): PlaybackController?
        fun worker(): ExecutorService?
        fun main(): Handler?
        fun app(): Context?
        fun modelPrefs(): SharedPreferences?
        fun toolCoordinator(): ToolCoordinator?
        val isGenerating: Boolean
        fun showConsent(proposalId: String?, describe: String?, safe: Boolean)
        fun clearConsent()
        fun resolveConsent(proposalId: String?, approve: Boolean)
        fun stopTurn()
        fun userLocale(): Locale?
        fun onVoiceStatus(status: String?)
        fun policyListenStarted()
        fun policyListenFinished()
        fun policyVoiceThinking()
        fun policySpeechStarted()
        fun policyPlaybackStarted()
        fun policySpeechFinished()
        fun policyGenerationFinished()
    }

    override fun modelHandle(): Long = host.modelHandle()
    override fun engine(): InferenceEngine = host.engine()
    override fun playback(): PlaybackController? = host.playback()
    override fun worker(): ExecutorService? = host.worker()
    override fun main(): Handler? = host.main()
    override fun app(): Context? = host.app()
    override fun modelPrefs(): SharedPreferences? = host.modelPrefs()
    override fun toolCoordinator(): ToolCoordinator? = host.toolCoordinator()
    override fun isGenerating(): Boolean = host.isGenerating
    override fun showConsent(id: String?, text: String?, safe: Boolean) = host.showConsent(id, text, safe)
    override fun clearConsent() = host.clearConsent()
    override fun resolveConsent(proposalId: String?, approve: Boolean) = host.resolveConsent(proposalId, approve)
    override fun stopTurn() = host.stopTurn()
    override fun userLocale(): Locale? = host.userLocale()
    override fun onVoiceStatus(): Consumer<String> = Consumer { status -> host.onVoiceStatus(status) }
    override fun policyListenStarted() = host.policyListenStarted()
    override fun policyListenFinished() = host.policyListenFinished()
    override fun policyVoiceThinking() = host.policyVoiceThinking()
    override fun policySpeechStarted() = host.policySpeechStarted()
    override fun policyPlaybackStarted() = host.policyPlaybackStarted()
    override fun policySpeechFinished() = host.policySpeechFinished()
    override fun policyGenerationFinished() = host.policyGenerationFinished()
}
