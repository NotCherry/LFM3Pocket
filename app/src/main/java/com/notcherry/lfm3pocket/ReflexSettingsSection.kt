package com.notcherry.lfm3pocket

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/**
 * Reflex Compiler settings card: evidence first, install only by the user.
 *
 * Shows each compiled candidate with held-out accuracy, risk, size and
 * support. Shadow mode only observes; installing still routes every proposal
 * through ToolCoordinator Approve/Reject. Rollback is always available.
 */
class ReflexSettingsSection(
    private val ui: SettingsUiFactory,
    private val store: ReflexStore,
    private val ioWorker: Executor? = null,
) {
    private var body: LinearLayout? = null
    private var ink: Int = 0
    private var inkMuted: Int = 0
    private var lastError: String? = null
    private val refreshGen = AtomicInteger(0)

    fun mount(configuration: LinearLayout, ink: Int, inkMuted: Int) {
        this.ink = ink
        this.inkMuted = inkMuted
        val card = StillwaterUi.settingsCard(
            configuration,
            ui.getString(R.string.settings_reflex_heading),
        )
        StillwaterUi.settingsHelp(card, ui.getString(R.string.settings_reflex_body))
        val container = LinearLayout(ui.settingsActivity())
        container.orientation = LinearLayout.VERTICAL
        card.addView(container)
        body = container
        refresh()
    }

    @Suppress("TooGenericExceptionCaught")
    fun refresh() {
        val container = body ?: return
        val gen = refreshGen.incrementAndGet()
        val worker = ioWorker
        if (worker == null) {
            val policies = store.refreshCandidates(System.currentTimeMillis())
            val progress = if (policies.isEmpty()) store.progress() else null
            render(container, policies, progress)
            return
        }
        worker.execute {
            val result = try {
                val policies = store.refreshCandidates(System.currentTimeMillis())
                val progress = if (policies.isEmpty()) store.progress() else null
                Triple(policies, progress, null as String?)
            } catch (err: Throwable) {
                Triple(emptyList<ReflexPolicy>(), null, err.message ?: err.javaClass.simpleName)
            }
            ui.settingsActivity().runOnUiThread {
                if (refreshGen.get() != gen) return@runOnUiThread
                val current = body ?: return@runOnUiThread
                result.third?.let { lastError = it }
                render(current, result.first, result.second)
            }
        }
    }

    private fun render(
        container: LinearLayout,
        policies: List<ReflexPolicy>,
        progress: ReflexProgress?,
    ) {
        container.removeAllViews()
        val error = lastError
        if (!error.isNullOrBlank()) {
            container.addView(label(error, inkMuted))
        }
        if (policies.isEmpty()) {
            addEmptyState(container, progress ?: store.progress())
            return
        }
        for (policy in policies) {
            container.addView(label(policy.label, ink))
            container.addView(label(evidenceLine(policy), inkMuted))
            addActions(container, policy)
        }
        val clear = ui.button(ui.getString(R.string.settings_reflex_clear))
        StillwaterUi.outlined(clear)
        clear.setOnClickListener { runStoreAction { store.clearTraces() } }
        container.addView(clear)
    }

    /**
     * Empty state with honest progress (audit panel 8): how many repeats
     * the strongest sequence has, what happens next, and the promise that
     * consent is never bypassed. Ink carries the bar; gold stays reserved
     * for the one primary action.
     */
    private fun addEmptyState(container: LinearLayout, progress: ReflexProgress) {
        val progressText = ui.getString(
            R.string.settings_reflex_progress,
            progress.repeated,
            progress.required,
        )
        container.addView(label(progressText, ink))
        val track = LinearLayout(ui.settingsActivity())
        track.orientation = LinearLayout.HORIZONTAL
        track.contentDescription = progressText
        val trackParams = LinearLayout.LayoutParams(-1, ui.dp(4))
        trackParams.topMargin = ui.dp(8)
        trackParams.bottomMargin = ui.dp(8)
        track.layoutParams = trackParams
        track.setBackgroundColor(StillwaterUi.BORDER_SUBTLE)
        if (progress.repeated > 0) {
            val fill = View(ui.settingsActivity())
            fill.setBackgroundColor(StillwaterUi.INK)
            fill.layoutParams = LinearLayout.LayoutParams(
                0,
                -1,
                progress.repeated.toFloat() / progress.required,
            )
            track.addView(fill)
            val rest = View(ui.settingsActivity())
            rest.layoutParams = LinearLayout.LayoutParams(
                0,
                -1,
                1f - progress.repeated.toFloat() / progress.required,
            )
            track.addView(rest)
        }
        container.addView(track)
        container.addView(label(ui.getString(R.string.settings_reflex_empty), inkMuted))
        container.addView(label(ui.getString(R.string.settings_reflex_consent), inkMuted))
    }

    private fun evidenceLine(policy: ReflexPolicy): String {
        val accuracy = (policy.heldOutAccuracy * 100).toInt()
        val risk = (policy.riskScore * 100).toInt()
        val shadow = policy.shadowAccuracy?.let { " · shadow ${(it * 100).toInt()}%" } ?: ""
        return ui.getString(
            R.string.settings_reflex_evidence,
            policy.state.name,
            accuracy,
            risk,
            policy.support,
            (policy.sizeBytes + 1023) / 1024,
        ) + shadow
    }

    private fun addActions(container: LinearLayout, policy: ReflexPolicy) {
        val row = LinearLayout(ui.settingsActivity())
        row.orientation = LinearLayout.HORIZONTAL
        when (policy.state) {
            ReflexState.CANDIDATE, ReflexState.ROLLED_BACK -> {
                row.addView(actionButton(R.string.settings_reflex_shadow) {
                    store.updatePolicy(ReflexCompiler.startShadow(policy))
                })
                if (policy.heldOutAccuracy >= ReflexCompiler.INSTALL_MIN_ACCURACY) {
                    row.addView(actionButton(R.string.settings_reflex_install) {
                        store.updatePolicy(ReflexCompiler.install(policy, userAccepted = true))
                    })
                }
            }
            ReflexState.SHADOW -> {
                if (policy.heldOutAccuracy >= ReflexCompiler.INSTALL_MIN_ACCURACY) {
                    row.addView(actionButton(R.string.settings_reflex_install) {
                        store.updatePolicy(ReflexCompiler.install(policy, userAccepted = true))
                    })
                }
                row.addView(actionButton(R.string.settings_reflex_rollback) {
                    store.updatePolicy(ReflexCompiler.rollback(policy))
                })
            }
            ReflexState.INSTALLED -> {
                row.addView(actionButton(R.string.settings_reflex_rollback) {
                    store.updatePolicy(ReflexCompiler.rollback(policy))
                })
            }
        }
        container.addView(row)
    }

    private fun actionButton(textRes: Int, action: () -> Unit) = ui.button(ui.getString(textRes)).apply {
        StillwaterUi.outlined(this)
        setOnClickListener { runStoreAction(action) }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun runStoreAction(action: () -> Unit) {
        lastError = null
        val worker = ioWorker
        if (worker == null) {
            try {
                action()
            } catch (t: Throwable) {
                lastError = t.message ?: t.javaClass.simpleName
            }
            refresh()
            return
        }
        worker.execute {
            val err = try {
                action()
                null
            } catch (t: Throwable) {
                t.message ?: t.javaClass.simpleName
            }
            ui.settingsActivity().runOnUiThread {
                lastError = err
                refresh()
            }
        }
    }

    private fun label(text: String, color: Int): TextView = ui.label(text, 13, color).apply {
        val params = LinearLayout.LayoutParams(-1, -2)
        params.topMargin = ui.dp(4)
        layoutParams = params
    }
}
