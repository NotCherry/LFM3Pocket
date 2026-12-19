package com.notcherry.lfm3pocket

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.provider.Settings
import org.json.JSONObject
import java.text.DateFormatSymbols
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
        val details = displayDetails(actionRequest, pickedCalendarLabel, tainted)
        val actionRisk = if (proposal == null) {
            ToolCoordinator.risk(actionRequest)
        } else {
            proposal.risk
        }
        val risk = riskText(actionRisk, actionRequest != null)
        // Coordinator result messages are English wire copy; known statuses
        // render localized (design-standards: app language 100%).
        val resultRes = resultResFor(outcome.status)
        val result = when {
            resultRes != null -> deps.activity.getString(resultRes)
            outcome.result == null -> ""
            else -> ToolCoordinator.stripUntrustedPrefix(outcome.result.message)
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
            statusText(outcome, pending),
            result,
            pending,
            approve,
            reject,
            showOpenSettings,
            openSettingsOverride,
            actionRisk == ToolCoordinator.Risk.CONFIRM,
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
                displayDetails(request, calendarLabel, proposal.tainted),
                riskText(proposal.risk, request != null),
                deps.activity.getString(
                    if (approve) R.string.tool_executing else R.string.tool_declining,
                ),
                "",
                false,
                null,
                null,
                showOpenSettings = false,
                openSettingsOverride = null,
                riskConfirm = proposal.risk == ToolCoordinator.Risk.CONFIRM,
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
                                displayDetails(request, calendarLabel, proposal.tainted),
                                riskText(proposal.risk, request != null),
                                deps.activity.getString(R.string.tool_status_failed),
                                msg,
                                false,
                                null,
                                null,
                                showOpenSettings = false,
                                openSettingsOverride = null,
                                riskConfirm = proposal.risk == ToolCoordinator.Risk.CONFIRM,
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

        /** Localized result sentence for known coordinator statuses, or null to show the raw result. */
        @JvmStatic
        fun resultResFor(status: String): Int? = when (status) {
            "DECLINED" -> R.string.tool_result_not_executed
            else -> null
        }

        /** String resource for a tool outcome status; the presenter resolves it in the app language. */
        @JvmStatic
        fun labelResFor(status: String, result: AndroidActionExecutor.ActionResult?): Int =
            when (status) {
                "PENDING_CONFIRMATION" -> R.string.tool_status_needs_approval
                "DECLINED" -> R.string.tool_status_declined
                "EXPIRED" -> R.string.tool_status_expired
                "PERMISSION_DENIED" -> R.string.tool_status_permission_denied
                "UNTRUSTED_SOURCE" -> R.string.tool_status_blocked
                "ALREADY_RESOLVED" -> R.string.tool_status_already_resolved
                "UNKNOWN_PROPOSAL" -> R.string.tool_status_no_longer_available
                else -> when {
                    result == null -> R.string.tool_status_unavailable
                    result.succeeded -> R.string.tool_status_complete
                    else -> R.string.tool_status_failed
                }
            }
    }

    private fun riskText(risk: ToolCoordinator.Risk, hasRequest: Boolean): String =
        deps.activity.getString(
            when {
                !hasRequest -> R.string.tool_risk_unavailable
                risk == ToolCoordinator.Risk.CONFIRM -> R.string.tool_risk_confirm
                else -> R.string.tool_risk_safe
            },
        )

    private fun statusText(outcome: ToolCoordinator.Outcome, pending: Boolean): String =
        if (pending) {
            // Consent expires after 60 s (ToolCoordinator.Proposal); say so on the card.
            deps.activity.getString(R.string.tool_status_needs_approval_expiring)
        } else {
            deps.activity.getString(labelResFor(outcome.status, outcome.result))
        }

    /**
     * Card copy in the app language. Timer/alarm become a human question with a human
     * duration ("Set a timer for 5 minutes?"); other tools keep the coordinator summary
     * until their own batch localizes them.
     */
    private fun displayDetails(
        request: ToolRegistry.Request?,
        calendarLabel: String,
        tainted: Boolean,
    ): String {
        val activity = deps.activity
        val body = when (request) {
            null -> activity.getString(R.string.android_action)
            is ToolRegistry.TimerRequest -> buildString {
                append(
                    activity.getString(
                        R.string.tool_timer_question,
                        localizedDuration(request.seconds),
                    ),
                )
                if (request.label.isNotBlank()) {
                    append('\n').append(activity.getString(R.string.tool_label_line, request.label))
                }
            }
            is ToolRegistry.AlarmRequest -> buildString {
                val time = String.format(Locale.US, "%02d:%02d", request.hour, request.minute)
                append(activity.getString(R.string.tool_alarm_question, time))
                if (request.label.isNotBlank()) {
                    append('\n').append(activity.getString(R.string.tool_label_line, request.label))
                }
                if (request.days.isNotEmpty()) {
                    val locale = activity.resources.configuration.locales[0]
                    val names = DateFormatSymbols(locale).weekdays
                    val days = request.days.joinToString(", ") { day ->
                        names.getOrElse(day) { day.toString() }
                    }
                    append('\n').append(activity.getString(R.string.tool_alarm_days, days))
                }
            }
            else -> return ToolCoordinator.formatForDisplay(request, calendarLabel, tainted)
        }
        return if (tainted) {
            body + "\n\n" + activity.getString(R.string.tool_tainted_note)
        } else {
            body
        }
    }

    private fun localizedDuration(totalSeconds: Int): String {
        val parts = ToolCoordinator.durationParts(totalSeconds)
        val plurals = intArrayOf(
            R.plurals.tool_duration_hours,
            R.plurals.tool_duration_minutes,
            R.plurals.tool_duration_seconds,
        )
        val words = parts.indices
            .filter { parts[it] > 0 }
            .map { deps.activity.resources.getQuantityString(plurals[it], parts[it], parts[it]) }
        return if (words.isEmpty()) {
            deps.activity.resources.getQuantityString(R.plurals.tool_duration_seconds, 0, 0)
        } else {
            words.joinToString(" ")
        }
    }
}
