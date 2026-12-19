package com.notcherry.lfm3pocket

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import java.util.UUID

/**
 * New-chat / clear / shared-intent actions for [MainActivity], extracted
 * verbatim from the thin-host split (batch 56). Turn submission (`send`,
 * retry, compact, stop) stays on the host; this only resets conversation
 * state around it, in the original order.
 */
internal class MainConversationActions(
    private val host: MainActivity,
) {
    fun shouldDeferNewChat(intent: Intent?): Boolean =
        intent != null &&
            (
                intent.getBooleanExtra(MainActivity.EXTRA_REQUEST_NEW_CHAT, false) ||
                    intent.getBooleanExtra(MainActivity.EXTRA_FRESH_CHAT, false)
            )

    fun handlePendingNewChatRequests(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(MainActivity.EXTRA_REQUEST_NEW_CHAT, false)) {
            requestNewChat(false)
            intent.removeExtra(MainActivity.EXTRA_REQUEST_NEW_CHAT)
            return
        }
        if (intent.getBooleanExtra(MainActivity.EXTRA_FRESH_CHAT, false)) {
            host.freshChatRequestedFromAssist = true
            requestNewChat(true)
            intent.removeExtra(MainActivity.EXTRA_FRESH_CHAT)
        }
    }

    fun consumeAssistantVoiceSessionIntent(intent: Intent?) {
        if (host.voiceCoordinator.consumeAssistantVoiceSessionIntent(intent)) {
            host.assistantVoiceSessionLaunchRequested = true
        }
    }

    fun onChatPanelNewChat() {
        host.cancelPendingResumeRestores()
        host.voiceCoordinator.cancelAllOnClear()
        host.speaking = false
        host.attachmentCoordinator.cancelPendingImportSilently()
        host.attachmentCoordinator.clearAndDeletePending(true)
        host.lastAssistantReply = ""
        if (host.voiceCoordinator.playbackActive()) host.playbackController.stop()
        host.chatPanel.clearToolCard()
        host.runtime.clearConversation()
        host.generating = host.runtime.isGenerating
        host.lastAssistantReply = ""
        // Clear must empty the screen itself, not rely on a session
        // emit reaching the viewer (#567): render the empty state and
        // drop the composer draft in the same tap.
        host.chatPanel.clearComposerInput()
        val clearedStatus = host.getString(R.string.chat_status_conversation_cleared)
        host.chatPanel.renderSnapshot(ChatSnapshot(emptyList(), clearedStatus, false))
        host.chatPanel.render(FlatTranscriptFormatter.EMPTY_TRANSCRIPT, clearedStatus)
        if (host.chatShellSection != null) host.chatShellSection.clearChatStatusForTurn()
        host.updateControls()
    }

    fun requestNewChat(fromSystemAssist: Boolean) {
        if (host.runtime.isGenerating) {
            StillwaterUi.showDialog(
                AlertDialog
                    .Builder(host)
                    .setTitle(R.string.reply_still_running_title)
                    .setMessage(R.string.reply_still_running_message)
                    .setPositiveButton(R.string.stop_and_start_new) { _, _ ->
                        host.runtime.stopTurn()
                        startFreshChat(fromSystemAssist)
                    }.setNegativeButton(R.string.keep_this_reply, null),
            )
            return
        }
        startFreshChat(fromSystemAssist)
    }

    fun startFreshChat(fromSystemAssist: Boolean) {
        host.cancelPendingResumeRestores()
        host.voiceCoordinator.cancelAllOnClear()
        host.speaking = false
        host.attachmentCoordinator.cancelPendingImportSilently()
        host.attachmentCoordinator.clearAndDeletePending(true)
        host.lastAssistantReply = ""
        if (host.voiceCoordinator.playbackActive()) host.playbackController.stop()
        if (host.chatPanel != null) host.chatPanel.clearToolCard()
        val id = UUID.randomUUID().toString()
        host.historyConversationId = id
        host.historyTitle = host.getString(R.string.new_conversation_title)
        if (host.chatShellSection != null) host.chatShellSection.setBrandTitle(host.historyTitle)
        host.runtime.setConversation(id, host.historyTitle)
        host.runtime.clearConversation()
        host.generating = host.runtime.isGenerating
        host.setSettingsOpen(false)
        val freshStatus =
            if (fromSystemAssist) {
                host.getString(R.string.fresh_chat_from_assist)
            } else {
                host.getString(R.string.new_chat_ready)
            }
        if (host.chatShellSection != null) host.chatShellSection.clearChatStatusForTurn()
        if (host.chatPanel != null) {
            host.chatPanel.clearComposerInput()
            host.chatPanel.renderSnapshot(ChatSnapshot(emptyList(), freshStatus, false))
            host.chatPanel.render(FlatTranscriptFormatter.EMPTY_TRANSCRIPT, freshStatus)
        }
        host.updateControls()
    }

    @Suppress("TooGenericExceptionCaught") // Verbatim: shared-photo failure is a status line.
    fun applyDraft(intent: Intent?) {
        if (intent == null || host.chatPanel == null) return
        val draft = intent.getStringExtra(MainActivity.EXTRA_DRAFT_TEXT)
        if (!draft.isNullOrBlank()) {
            host.chatPanel.setDraft(draft)
            intent.removeExtra(MainActivity.EXTRA_DRAFT_TEXT)
        }
        val shared = intent.getStringExtra(MainActivity.EXTRA_SHARED_IMAGE)
        if (!shared.isNullOrBlank()) {
            intent.removeExtra(MainActivity.EXTRA_SHARED_IMAGE)
            try {
                host.attachmentCoordinator.copySelectedPhoto(Uri.parse(shared))
            } catch (failed: Exception) {
                host.setChatStatus(host.getString(R.string.status_photo_import_failed, failed.message))
            }
        }
        val sharedDocs = intent.getStringArrayListExtra(MainActivity.EXTRA_SHARED_DOCUMENTS)
        if (!sharedDocs.isNullOrEmpty()) {
            intent.removeExtra(MainActivity.EXTRA_SHARED_DOCUMENTS)
            val uris = ArrayList<Uri>(sharedDocs.size)
            for (s in sharedDocs) {
                if (!s.isNullOrBlank()) uris.add(Uri.parse(s))
            }
            host.attachmentCoordinator.importDocumentUris(uris)
        }
    }
}
