package com.notcherry.lfm3pocket

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.provider.Settings
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.function.BooleanSupplier
import java.util.function.Supplier

/**
 * Renders Android tool action cards, handles user approval/rejection via [ToolCoordinator],
 * syncs runtime consent state, and persists completed tool outcomes to history (#322).
 */
internal class ToolOutcomePresenter(private val deps: Deps) {
    @Suppress("LongParameterList") // Preserves existing Java constructor signature.
    class Deps(
        @JvmField val activity: Activity,
        @JvmField val runtime: ModelRuntime,
        @JvmField val historyRepository: HistoryRepository,
        @JvmField val worker: ExecutorService,
        @JvmField val mainHandler: Handler,
        @JvmField val chatPanel: Supplier<ChatPanel?>,
        @JvmField val historyConversationId: Supplier<String>,
        @JvmField val historyTitle: Supplier<String>,
        @JvmField val isDestroyed: BooleanSupplier,
    )

    private var toolCoordinator: ToolCoordinator? = null

    fun present(outcome: ToolCoordinator.Outcome?) {
        if (outcome == null) return
        val request = outcome.proposal?.request
        present(request, outcome)
    }

    fun present(request: ToolRegistry.Request?, outcome: ToolCoordinator.Outcome?) {
        if (outcome == null || deps.chatPanel.get() == null) return
        toolCoordinator =
            (deps.activity.application as Lfm3PocketApplication).toolCoordinator()
        render(outcome.proposal, request, outcome)
    }

    private fun render(
        proposal: ToolCoordinator.Proposal?,
        request: ToolRegistry.Request?,
        outcome: ToolCoordinator.Outcome,
    ) {
        val panel = deps.chatPanel.get() ?: return
        val pending = proposal != null && outcome.status == "PENDING_CONFIRMATION"
        val actionRequest = if (proposal != null) proposal.request else request
        var pickedCalendarLabel = ""
        try {
            pickedCalendarLabel = RuntimePreferences(deps.activity).calendarWriteLabel()
        } catch (ignored: RuntimeException) {
            // Keep the empty label when preferences are unavailable.
        }
        val tainted = proposal != null && proposal.tainted
        val details = if (actionRequest == null) {
            "Android action"
        } else {
            ToolCoordinator.formatForDisplay(actionRequest, pickedCalendarLabel, tainted)
        }
        val actionRisk = if (proposal == null) {
            ToolCoordinator.risk(actionRequest)
        } else {
            proposal.risk
        }
        val risk = if (actionRequest == null) {
            "Risk unavailable"
        } else if (actionRisk == ToolCoordinator.Risk.CONFIRM) {
            "Risk: confirmation required"
        } else {
            "Risk: safe action"
        }
        val result = if (outcome.result == null) {
            ""
        } else {
            ToolCoordinator.stripUntrustedPrefix(outcome.result.message)
        }
        val approve: Runnable? = if (pending && proposal != null) {
            Runnable { resolve(proposal, actionRequest, true) }
        } else {
            null
        }
        val reject: Runnable? = if (pending && proposal != null) {
            Runnable { resolve(proposal, actionRequest, false) }
        } else {
            null
        }
        val showOpenSettings = !pending && shouldShowOpenSettings(outcome.status)
        val openSettingsOverride: Runnable? =
            if (showOpenSettings && requiresSystemAppSettings(result)) {
                Runnable { openSystemAppSettings() }
            } else {
                null
            }
        panel.renderToolCard(
            details,
            risk,
            labelFor(outcome),
            result,
            pending,
            approve,
            reject,
            showOpenSettings,
            openSettingsOverride,
        )
        if (pending && proposal != null) {
            deps.runtime.showConsent(
                proposal.id,
                details,
                proposal.risk == ToolCoordinator.Risk.SAFE,
            )
        } else {
            deps.runtime.clearConsent()
        }
        if (!pending && actionRequest != null && outcome.result != null) {
            deps.runtime.recordToolOutcomeInSession(proposal, actionRequest, outcome)
            persist(proposal, actionRequest, outcome)
        }
    }

    private fun openSystemAppSettings() {
        try {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", deps.activity.packageName, null),
            )
            deps.activity.startActivity(intent)
        } catch (ignored: RuntimeException) {
            // Device policy or missing Settings activity — fail safely.
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun resolve(
        proposal: ToolCoordinator.Proposal,
        request: ToolRegistry.Request?,
        approve: Boolean,
    ) {
        if (deps.isDestroyed.getAsBoolean()) return
        val panel = deps.chatPanel.get()
        var pickedCalendarLabel = ""
        try {
            pickedCalendarLabel = RuntimePreferences(deps.activity).calendarWriteLabel()
        } catch (ignored: RuntimeException) {
            // Keep the empty label when preferences are unavailable.
        }
        val calendarLabel = pickedCalendarLabel
        if (panel != null) {
            panel.renderToolCard(
                ToolCoordinator.formatForDisplay(request, calendarLabel, proposal.tainted),
                if (proposal.risk == ToolCoordinator.Risk.CONFIRM) {
                    "Risk: confirmation required"
                } else {
                    "Risk: safe action"
                },
                if (approve) "Executing Android action…" else "Declining Android action…",
                "",
                false,
                null,
                null,
            )
        }
        deps.worker.execute {
            val outcome = try {
                val coordinator = toolCoordinator ?: throw NullPointerException()
                if (approve) {
                    coordinator.approve(proposal.id)
                } else {
                    coordinator.reject(proposal.id)
                }
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                deps.mainHandler.post {
                    if (!deps.isDestroyed.getAsBoolean()) {
                        val p = deps.chatPanel.get()
                        if (p != null) {
                            p.renderToolCard(
                                ToolCoordinator.formatForDisplay(
                                    request,
                                    calendarLabel,
                                    proposal.tainted,
                                ),
                                if (proposal.risk == ToolCoordinator.Risk.CONFIRM) {
                                    "Risk: confirmation required"
                                } else {
                                    "Risk: safe action"
                                },
                                "Action failed",
                                msg,
                                false,
                                null,
                                null,
                            )
                        }
                        deps.runtime.clearConsent()
                    }
                }
                return@execute
            }
            deps.mainHandler.post {
                if (!deps.isDestroyed.getAsBoolean()) render(proposal, request, outcome)
            }
        }
    }

    private fun persist(
        proposal: ToolCoordinator.Proposal?,
        request: ToolRegistry.Request,
        outcome: ToolCoordinator.Outcome,
    ) {
        val requestId = proposal?.id ?: UUID.randomUUID().toString()
        val arguments = JSONObject(request.arguments).toString()
        val wire = ToolCoordinator.wireName(request)
        val execution = HistoryRepository.ToolExecution(
            requestId,
            wire,
            arguments,
            outcome.result.succeeded,
            outcome.result.status ?: throw NullPointerException(),
            ToolCoordinator.stripUntrustedPrefix(outcome.result.message),
            System.currentTimeMillis(),
        )
        val conversationId = deps.historyConversationId.get()
        val title = deps.historyTitle.get()
        try {
            deps.worker.execute {
                deps.historyRepository.appendToolOutcome(conversationId, title, execution)
            }
        } catch (ignored: RejectedExecutionException) {
            // Activity teardown owns no UI work; the in-flight generation path remains unaffected.
        }
    }

    companion object {
        @JvmStatic
        fun shouldShowOpenSettings(status: String?): Boolean =
            status == "PERMISSION_DENIED"

        @JvmStatic
        fun requiresSystemAppSettings(resultMessage: String?): Boolean =
            resultMessage != null &&
                resultMessage.lowercase(Locale.US).contains("android app settings")

        @JvmStatic
        fun labelFor(outcome: ToolCoordinator.Outcome): String =
            labelFor(outcome.status, outcome.result)

        @JvmStatic
        fun labelFor(status: String, result: AndroidActionExecutor.ActionResult?): String =
            when (status) {
                "PENDING_CONFIRMATION" -> "Needs your approval"
                "DECLINED" -> "Declined"
                "EXPIRED" -> "Approval expired"
                "PERMISSION_DENIED" -> "Permission denied"
                "UNTRUSTED_SOURCE" -> "Request blocked"
                "ALREADY_RESOLVED" -> "Action already resolved"
                "UNKNOWN_PROPOSAL" -> "Action no longer available"
                else -> {
                    if (result == null) {
                        "Action unavailable"
                    } else if (result.succeeded) {
                        "Action complete"
                    } else {
                        "Action failed"
                    }
                }
            }
    }
}
