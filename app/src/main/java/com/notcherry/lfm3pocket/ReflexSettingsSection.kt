package com.notcherry.lfm3pocket

import android.widget.LinearLayout
import android.widget.TextView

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
) {
    private var body: LinearLayout? = null
    private var ink: Int = 0
    private var inkMuted: Int = 0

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

    private fun refresh() {
        val container = body ?: return
        container.removeAllViews()
        val policies = store.refreshCandidates(System.currentTimeMillis())
        if (policies.isEmpty()) {
            container.addView(label(ui.getString(R.string.settings_reflex_empty), inkMuted))
            return
        }
        for (policy in policies) {
            container.addView(label(policy.label, ink))
            container.addView(label(evidenceLine(policy), inkMuted))
            addActions(container, policy)
        }
        val clear = ui.button(ui.getString(R.string.settings_reflex_clear))
        StillwaterUi.outlined(clear)
        clear.setOnClickListener {
            store.clearTraces()
            refresh()
        }
        container.addView(clear)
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
        setOnClickListener {
            runCatching { action() }
            refresh()
        }
    }

    private fun label(text: String, color: Int): TextView = ui.label(text, 13, color).apply {
        val params = LinearLayout.LayoutParams(-1, -2)
        params.topMargin = ui.dp(4)
        layoutParams = params
    }
}
