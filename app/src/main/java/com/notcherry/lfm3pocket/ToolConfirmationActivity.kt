package com.notcherry.lfm3pocket

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/** Internal foreground consent UI. Intents carry only a random proposal ID, never editable tool arguments. */
class ToolConfirmationActivity : Activity() {
    private var coordinator: ToolCoordinator? = null
    private var id: String? = null
    private lateinit var details: TextView
    private lateinit var status: TextView
    private lateinit var approve: Button
    private lateinit var reject: Button
    private lateinit var done: Button
    private var attachedInterfaceScale = InterfaceSize.DEFAULT
    private var attachedLanguageTag: String? = null

    override fun attachBaseContext(newBase: Context) {
        attachedInterfaceScale = InterfaceSize.read(newBase)
        attachedLanguageTag = AppLanguage.selectedTag(newBase)
        super.attachBaseContext(AppLanguage.wrap(InterfaceSize.wrap(newBase)))
    }

    override fun onResume() {
        super.onResume()
        InterfaceSize.recreateIfChanged(this, attachedInterfaceScale)
        AppLanguage.recreateIfChanged(this, attachedLanguageTag)
    }

    private fun dp(n: Int): Int = (n * resources.displayMetrics.density).roundToInt()

    @Suppress("LongMethod") // Mechanical conversion; preserves Java onCreate layout sequence.
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val coord = (application as Lfm3PocketApplication).toolCoordinator()
        coordinator = coord
        id = intent.getStringExtra("proposal_id")
        val surface = StillwaterUi.SURFACE
        val ink = StillwaterUi.INK
        val inkMuted = StillwaterUi.MUTED
        val border = StillwaterUi.LINE
        val minTouch = maxOf(dp(48), InterfaceSize.minTouchPx(this))

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(surface)
        StillwaterUi.applySystemAndImeInsets(this, root, dp(20), dp(16), dp(20), dp(16))

        val heading = TextView(this)
        heading.setText(R.string.android_action)
        heading.textSize = 28f
        heading.setTextColor(ink)
        heading.typeface = StillwaterUi.serif(this)
        StillwaterReadable.prepareWrappingLabel(heading)
        root.addView(heading)

        val subtitle = TextView(this)
        subtitle.setText(R.string.approve_exact_action)
        subtitle.setTextColor(inkMuted)
        subtitle.textSize = 13f
        subtitle.typeface = StillwaterUi.sans(this)
        StillwaterReadable.prepareWrappingLabel(subtitle)
        subtitle.setPadding(0, dp(6), 0, dp(12))
        root.addView(subtitle)

        val scroll = ScrollView(this)
        val panel = GradientDrawable()
        panel.setColor(StillwaterUi.CODE_BG)
        panel.cornerRadius = dp(2).toFloat()
        panel.setStroke(maxOf(1, dp(1)), border)
        details = TextView(this)
        details.id = R.id.tool_details
        details.textSize = 14f
        details.setTextColor(ink)
        details.typeface = StillwaterUi.mono(this)
        details.setTextIsSelectable(true)
        details.setPadding(dp(14), dp(12), dp(14), dp(12))
        details.background = panel
        scroll.addView(details)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        status = TextView(this)
        status.id = R.id.tool_status
        status.textSize = 13f
        status.typeface = StillwaterUi.sans(this)
        status.setTextColor(inkMuted)
        StillwaterReadable.prepareWrappingLabel(status)
        status.setPadding(0, dp(12), 0, dp(12))
        root.addView(status)

        val buttons = LinearLayout(this)
        buttons.orientation = LinearLayout.HORIZONTAL
        reject = Button(this)
        reject.setText(R.string.reject)
        reject.id = R.id.tool_reject
        StillwaterUi.dangerOutlined(reject)
        StillwaterReadable.prepareWrappingControl(reject, minTouch)

        approve = Button(this)
        approve.setText(R.string.approve)
        approve.id = R.id.tool_approve
        StillwaterUi.primary(approve)
        StillwaterReadable.prepareWrappingControl(approve, minTouch)

        val rejectParams = LinearLayout.LayoutParams(0, -2, 1f)
        rejectParams.rightMargin = dp(8)
        buttons.addView(reject, rejectParams)
        buttons.addView(approve, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(buttons)

        done = Button(this)
        done.id = R.id.tool_done
        done.setText(R.string.done)
        StillwaterUi.outlined(done)
        StillwaterReadable.prepareWrappingControl(done, minTouch)
        done.setOnClickListener { finish() }
        val doneParams = LinearLayout.LayoutParams(-1, -2)
        doneParams.topMargin = dp(8)
        done.visibility = View.GONE
        root.addView(done, doneParams)

        setContentView(root)
        val outcome = coord.lookup(id)
        var pickedCalendarLabel = ""
        try {
            pickedCalendarLabel = RuntimePreferences(this).calendarWriteLabel()
        } catch (_: RuntimeException) {
            // Keep the empty label, as in Java.
        }
        val proposal = outcome.proposal
        if (proposal != null) {
            details.text = ToolCoordinator.formatForDisplay(
                proposal.request,
                pickedCalendarLabel,
                proposal.tainted,
            )
        } else {
            details.setText(R.string.tool_not_pending)
        }
        show(outcome)
        approve.setOnClickListener { executeAsync(true) }
        reject.setOnClickListener { executeAsync(false) }
    }

    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch-Throwable path.
    private fun executeAsync(approved: Boolean) {
        approve.isEnabled = false
        reject.isEnabled = false
        status.setText(if (approved) R.string.tool_executing else R.string.tool_declining)
        status.setTextColor(StillwaterUi.MUTED)
        val app = application as Lfm3PocketApplication
        app.toolIoExecutor().execute {
            val outcome: ToolCoordinator.Outcome
            try {
                val coord = coordinator ?: throw NullPointerException()
                outcome = if (approved) coord.approve(id) else coord.reject(id)
            } catch (t: Throwable) {
                val errMsg = t.message ?: t.javaClass.simpleName
                runOnUiThread {
                    app.modelRuntime().clearConsent()
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    status.text = getString(
                        R.string.tool_action_result_format,
                        getString(R.string.tool_failed_status),
                        errMsg,
                    )
                    status.setTextColor(StillwaterUi.DANGER)
                    done.visibility = View.VISIBLE
                    setResult(RESULT_OK, Intent().putExtra("proposal_id", id))
                }
                return@execute
            }
            runOnUiThread {
                app.modelRuntime().clearConsent()
                if (isFinishing || isDestroyed) return@runOnUiThread
                resolve(outcome)
            }
        }
    }

    private fun show(outcome: ToolCoordinator.Outcome) {
        val pending = outcome.status == "PENDING_CONFIRMATION"
        approve.isEnabled = pending
        reject.isEnabled = pending
        done.visibility = if (pending) View.GONE else View.VISIBLE
        if (pending) {
            status.setText(R.string.tool_confirm_prompt)
            status.setTextColor(StillwaterUi.MUTED)
        } else {
            val result = outcome.result
            val resultRes = ToolOutcomePresenter.resultResFor(outcome.status)
            val msg = when {
                resultRes != null -> getString(resultRes)
                result == null -> ""
                else -> ToolCoordinator.stripUntrustedPrefix(result.message)
            }
            status.text = getString(
                R.string.tool_action_result_format,
                getString(ToolOutcomePresenter.labelResFor(outcome.status, result)),
                msg,
            )
            val ok = result != null && result.succeeded
            status.setTextColor(if (ok) StillwaterUi.OK else StillwaterUi.DANGER)
        }
    }

    private fun resolve(outcome: ToolCoordinator.Outcome) {
        show(outcome)
        setResult(RESULT_OK, Intent().putExtra("proposal_id", id))
    }

    override fun onDestroy() {
        val coord = coordinator
        if (isFinishing && coord != null && coord.lookup(id).status == "PENDING_CONFIRMATION") {
            coord.reject(id)
        }
        super.onDestroy()
    }
}
