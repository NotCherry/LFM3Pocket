package com.notcherry.lfm3pocket

/**
 * [ModelRuntime.Ui] callbacks for [MainActivity], extracted verbatim from the
 * anonymous viewer in the thin-host split (batch 56). State stays on the host;
 * this only forwards runtime events to the chat shell exactly as before.
 */
internal class MainRuntimeViewer(
    private val host: MainActivity,
) : ModelRuntime.Ui {
    private var lastRunning: Boolean? = null
    private var lastMessage: String? = null

    override fun onChat(
        transcript: String,
        message: String,
        running: Boolean,
    ) {
        if (host.destroyed || host.chatPanel == null || host.chatShellSection == null) return
        host.generating = running
        host.chatPanel.render(transcript, message)
        host.chatShellSection.clearChatStatusForTurn()
        if (lastRunning != running || lastMessage != message) {
            lastRunning = running
            lastMessage = message
            host.updateControls()
        }
    }

    override fun onSnapshot(snapshot: ChatSnapshot) {
        if (host.destroyed || host.chatPanel == null) return
        host.chatPanel.renderSnapshot(snapshot)
    }

    override fun onAssistantReply(text: String?) {
        if (!text.isNullOrBlank()) {
            host.lastAssistantReply = text
            host.updateControls()
        }
    }

    override fun onHistoryTitle(title: String?) {
        if (title.isNullOrBlank()) return
        host.historyTitle = title
        if (host.chatShellSection != null) host.chatShellSection.setBrandTitle(host.historyTitle)
    }

    override fun onPlayback(message: String?) {
        if (host.destroyed || host.chatShellSection == null) return
        host.setChatStatus(message)
        host.updateControls()
    }

    override fun onSpeech(
        active: Boolean,
        message: String?,
    ) {
        if (host.destroyed || host.chatShellSection == null) return
        host.speaking = active
        host.setChatStatus(message)
        host.updateControls()
    }

    override fun onToolOutcome(
        request: ToolRegistry.Request,
        outcome: ToolCoordinator.Outcome,
    ) {
        if (host.destroyed) return
        host.presentToolOutcome(request, outcome)
    }

    override fun onVoiceStatus(message: String?) {
        if (host.destroyed || host.chatShellSection == null) return
        if (message != null) {
            host.voiceUiStatus = message
            host.setChatStatus(message)
        }
        host.updateControls()
    }

    override fun onModelStateChanged(
        loaded: Boolean,
        message: String?,
    ) {
        if (host.destroyed || host.chatShellSection == null) return
        if (host.runtime != null && !host.runtime.isLoading() && !host.runtime.isUnloading()) {
            host.modelBusy = false
        }
        if (!loaded) {
            host.generating = host.runtime != null && host.runtime.isGenerating
            host.speaking = false
        }
        if (!message.isNullOrEmpty()) {
            host.setChatStatus(message)
        }
        host.updateControls()
    }

    override fun isUsable(): Boolean = !host.destroyed && host.chatPanel != null
}
