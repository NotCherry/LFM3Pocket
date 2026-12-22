package com.notcherry.lfm3pocket

import android.app.AlertDialog
import android.content.Intent
import java.util.UUID
import java.util.function.Consumer

/**
 * Startup / resume sequencing for [MainActivity], extracted verbatim from the
 * thin-host split (batch 56): stored-settings load, model-restore flow,
 * delayed resume restores, and conversation adoption. Lifecycle order in
 * `onCreate` is unchanged; the host delegates at the same points.
 */
internal class MainStartupCoordinator(
    private val host: MainActivity,
) {
    fun loadStoredSettings() {
        host.settingsStore.load(
            Consumer { settings ->
                if (host.destroyed) return@Consumer
                host.inferenceSettings = settings
                host.inferenceEngine.configure(settings)
                host.settingsLoaded = true
                host.syncInlineSettingsFields()
                host.updateControls()
            },
            Consumer { error ->
                if (host.destroyed) return@Consumer
                host.inferenceSettings = InferenceSettings.DEFAULT
                host.inferenceEngine.configure(host.inferenceSettings)
                host.settingsLoaded = true
                host.setChatStatus(host.getString(R.string.status_settings_unavailable_defaults, error))
                host.syncInlineSettingsFields()
                host.updateControls()
            },
        )
        host.imageSettingsStore.load(
            Consumer { settings ->
                if (host.destroyed) return@Consumer
                host.imageSettings = settings
                host.imageSettingsLoaded = true
                if (host.imageSettingsSection != null) host.imageSettingsSection.syncFields()
            },
            Consumer { error ->
                if (host.destroyed) return@Consumer
                host.imageSettings = ImageSettings.DEFAULT
                host.imageSettingsLoaded = true
                if (host.imageSettingsSection != null) host.imageSettingsSection.syncFields()
                host.setChatStatus(host.getString(R.string.status_image_settings_unavailable_defaults, error))
            },
        )
    }

    fun restoreModelAndStartupFlow(intent: Intent?) {
        host.searchConfig = SearchConfig.fromPreferences(host.pocketPreferences())
        host.searchEndpoint = host.searchConfig.endpoint
        host.searchEnabled = host.searchConfig.isReady()
        host.syncInlineSettingsFields()
        host.syncBackgroundControls()
        val launchNewChat = host.shouldDeferNewChat(intent)
        host.consumeAssistantVoiceSessionIntent(intent)
        val modelInMemory = host.runtime.handle() != 0L && !host.runtime.isUnloading()
        if (modelInMemory) {
            if (!launchNewChat && !host.runtime.isGenerating) {
                val activeProj = host.runtime.loadedProjectorKey()
                host.setChatStatus(
                    if (activeProj == null || activeProj.isEmpty()) {
                        host.getString(R.string.status_text_model_ready)
                    } else {
                        host.getString(R.string.status_omni_model_ready)
                    },
                )
            }
        } else if (host.runtime.isLoading()) {
            host.modelBusy = true
            host.setChatStatus(R.string.loading_model)
            host.updateControls()
        } else if (!host.modelImportCoordinator.loadDefaultOnStartup() && host.runtime.handle() == 0L) {
            host.setChatStatus(R.string.status_no_model_loaded)
        }
        if (launchNewChat) {
            host.mainHandler.post { host.handlePendingNewChatRequests(intent) }
        } else {
            // Resume path: re-apply persisted history if async restore raced with startup/model load.
            scheduleResumeRestores(host.historyConversationId)
        }
        if (host.pendingSwitchId != null) confirmSwitchConversation()
        host.voiceCoordinator.maybeStartPendingAssistantVoiceSession()
    }

    fun scheduleResumeRestores(resumeId: String?) {
        cancelPendingResumeRestores()
        if (resumeId.isNullOrEmpty()) return
        val delays = longArrayOf(1200L, 3500L)
        for (delay in delays) {
            val task =
                Runnable {
                    if (host.destroyed || host.runtime == null) return@Runnable
                    if (resumeId != host.historyConversationId) return@Runnable
                    if (resumeId != host.runtime.conversationId()) return@Runnable
                    if (host.runtime.isGenerating) return@Runnable
                    if (host.runtime.hasTranscript()) return@Runnable
                    host.runtime.restoreOpenConversation()
                }
            host.pendingResumeRestores.add(task)
            host.mainHandler.postDelayed(task, delay)
        }
    }

    fun cancelPendingResumeRestores() {
        for (task in host.pendingResumeRestores) {
            host.mainHandler.removeCallbacks(task)
        }
        host.pendingResumeRestores.clear()
    }

    @Suppress("ComplexCondition") // Verbatim adoption guard from MainActivity.
    fun adoptConversation(intent: Intent?) {
        cancelPendingResumeRestores()
        val requested = intent?.getStringExtra(MainActivity.EXTRA_HISTORY_CONVERSATION_ID)
        val requestedTitle = intent?.getStringExtra(MainActivity.EXTRA_HISTORY_TITLE)
        val explicit = !requested.isNullOrBlank()
        val prefs = host.pocketPreferences()
        val choice =
            OpenConversation.choose(
                if (explicit) requested else null,
                prefs.getString("history_conversation_id", ""),
                host.runtime.conversationId(),
                host.runtime.isGenerating,
                UUID.randomUUID().toString(),
            )
        val id = choice.id
        val title =
            if (!requestedTitle.isNullOrBlank()) {
                requestedTitle
            } else {
                prefs.getString("history_title", host.runtime.historyTitle())
            }
        if (choice.confirmSwitch) {
            host.pendingSwitchId = id
            host.pendingSwitchTitle = title
            host.historyConversationId = host.runtime.conversationId()
            host.historyTitle = host.runtime.historyTitle()
            return
        }
        val newChatIntent =
            intent != null &&
                (
                    intent.getBooleanExtra(MainActivity.EXTRA_REQUEST_NEW_CHAT, false) ||
                        intent.getBooleanExtra(MainActivity.EXTRA_FRESH_CHAT, false)
                )
        val resumeFromStored =
            !newChatIntent &&
                (
                    explicit ||
                        prefs.getString("history_conversation_id", "")?.isNotBlank() == true
                )
        if (!host.runtime.isGenerating &&
            host.runtime.conversationId().isNotBlank() &&
            (id != host.runtime.conversationId() || resumeFromStored)
        ) {
            host.runtime.clearConversation()
            host.lastAssistantReply = ""
        }
        host.historyConversationId = id
        host.historyTitle =
            if (title.isNullOrBlank()) {
                host.getString(R.string.new_conversation_title)
            } else {
                title
            }
        host.runtime.setConversation(host.historyConversationId, host.historyTitle)
        if (!newChatIntent) {
            host.runtime.restoreOpenConversation()
        }
    }

    fun confirmSwitchConversation() {
        val id = host.pendingSwitchId
        val title = host.pendingSwitchTitle
        host.pendingSwitchId = null
        host.pendingSwitchTitle = null
        StillwaterUi.showDialog(
            AlertDialog
                .Builder(host)
                .setTitle(R.string.reply_still_running_title)
                .setMessage(R.string.reply_still_running_message)
                .setPositiveButton(R.string.stop_and_start_new) { _, _ ->
                    host.runtime.stopTurn()
                    host.runtime.clearConversation()
                    host.lastAssistantReply = ""
                    host.historyConversationId = id
                    host.historyTitle =
                        if (title.isNullOrBlank()) {
                            host.getString(R.string.new_conversation_title)
                        } else {
                            title
                        }
                    host.runtime.setConversation(host.historyConversationId, host.historyTitle)
                    if (host.chatShellSection != null) {
                        host.chatShellSection.setBrandTitle(host.historyTitle)
                    }
                }.setNegativeButton(R.string.keep_this_reply) { _, _ ->
                    host.historyConversationId = host.runtime.conversationId()
                    host.historyTitle = host.runtime.historyTitle()
                },
        )
    }
}
