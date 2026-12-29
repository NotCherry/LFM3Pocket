package com.notcherry.lfm3pocket

import android.app.Activity
import android.app.AlertDialog
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Voice capture Approve/Reject card (spec §2, FP-8.2): the offline transcript
 * is editable, the deterministic proposal (vault note / calendar event /
 * reminder) is previewed exactly as it will be saved, and nothing is written
 * until Approve runs the existing guarded tool (`note_create`,
 * `create_event`, `set_reminder`). Low-confidence classification preselects
 * nothing silently — the kind radio group is the user's choice.
 */
object VoiceCaptureDialog {
    fun show(activity: Activity, transcript: String, onStatus: (String) -> Unit) {
        val now = ZonedDateTime.now()
        val result = VoiceCapture.classify(transcript, now)
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val views = buildViews(activity, transcript, result)
        lateinit var dialog: AlertDialog
        val builder = AlertDialog.Builder(activity)
            .setTitle(R.string.voice_capture_title)
            .setView(views.scroll)
            .setPositiveButton(R.string.approve, null)
            .setNegativeButton(R.string.reject) { _, _ ->
                onStatus(activity.getString(R.string.voice_capture_rejected))
            }
            .setOnDismissListener { scope.coroutineContext[Job]?.cancel() }
        fun refresh() {
            val kind = views.selectedKind()
            val proposal = VoiceCapture.proposalFor(kind, views.transcript.text.toString(), now)
            views.summary.text = summaryText(activity, proposal, result.needsChoice)
        }
        views.kinds.setOnCheckedChangeListener { _, _ -> refresh() }
        views.transcript.addTextChangedListener(simpleWatcher { refresh() })
        fun approve() {
            val text = views.transcript.text.toString().trim()
            if (text.isEmpty()) {
                onStatus(activity.getString(R.string.voice_capture_empty))
                return
            }
            val proposal = VoiceCapture.proposalFor(views.selectedKind(), text, now)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = false
            scope.launch {
                val app = activity.application as Lfm3PocketApplication
                val outcome = withContext(Dispatchers.IO) {
                    app.actionExecutor().execute(proposal.toolName, proposal.toolArguments())
                }
                if (activity.isFinishing || activity.isDestroyed) return@launch
                val message = ToolCoordinator.stripUntrustedPrefix(outcome.message)
                onStatus(
                    if (outcome.succeeded) {
                        activity.getString(R.string.voice_capture_saved, message)
                    } else {
                        activity.getString(R.string.voice_capture_failed, message)
                    },
                )
                if (dialog.isShowing) dialog.dismiss()
            }
        }
        dialog = StillwaterUi.showDialog(builder)
        refresh()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener { approve() }
    }

    private class Views(
        val scroll: ScrollView,
        val transcript: EditText,
        val kinds: RadioGroup,
        val summary: TextView,
        private val kindIds: Map<Int, CaptureKind>,
    ) {
        fun selectedKind(): CaptureKind = kindIds[kinds.checkedRadioButtonId] ?: CaptureKind.NOTE
    }

    private fun buildViews(activity: Activity, transcript: String, result: CaptureResult): Views {
        val padding = (16 * activity.resources.displayMetrics.density).toInt()
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }
        column.addView(label(activity, R.string.voice_capture_transcript))
        val transcriptField = EditText(activity).apply {
            setText(transcript)
            hint = activity.getString(R.string.voice_capture_transcript)
            minLines = 2
            StillwaterUi.styleBoxedInput(this)
        }
        column.addView(transcriptField)
        column.addView(label(activity, R.string.voice_capture_kind))
        val kindIds = mutableMapOf<Int, CaptureKind>()
        val kinds = RadioGroup(activity)
        for (kind in CaptureKind.entries) {
            val button = RadioButton(activity).apply {
                text = activity.getString(kindLabelRes(kind))
                id = android.view.View.generateViewId()
                isChecked = kind == result.proposal.kind
            }
            kindIds[button.id] = kind
            kinds.addView(button)
        }
        column.addView(kinds)
        val summary = TextView(activity)
        column.addView(summary)
        val scroll = ScrollView(activity).apply { addView(column) }
        return Views(scroll, transcriptField, kinds, summary, kindIds)
    }

    private fun label(activity: Activity, resId: Int): TextView =
        TextView(activity).apply { text = activity.getString(resId) }

    private fun kindLabelRes(kind: CaptureKind): Int =
        when (kind) {
            CaptureKind.NOTE -> R.string.voice_capture_kind_note
            CaptureKind.EVENT -> R.string.voice_capture_kind_event
            CaptureKind.REMINDER -> R.string.voice_capture_kind_reminder
        }

    private fun summaryText(activity: Activity, proposal: CaptureProposal, needsChoice: Boolean): String {
        val lines = mutableListOf<String>()
        if (needsChoice) lines.add(activity.getString(R.string.voice_capture_choose_kind))
        lines.add(activity.getString(R.string.voice_capture_summary_title, proposal.title))
        proposal.scheduledAt?.let { whenParsed ->
            val formatted = whenParsed.dateTime.format(
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT),
            )
            val suffixRes = when {
                proposal.whenIsDefault -> R.string.voice_capture_when_default
                !whenParsed.hasTime -> R.string.voice_capture_when_all_day
                else -> null
            }
            val suffix = suffixRes?.let { " " + activity.getString(it) }.orEmpty()
            lines.add(activity.getString(R.string.voice_capture_summary_when, formatted + suffix))
        }
        if (proposal.kind == CaptureKind.NOTE) {
            lines.add(
                WorkspacePath.formatMarkdownNote(
                    proposal.title, proposal.body, proposal.tags, ZonedDateTime.now(),
                ),
            )
        }
        lines.add(activity.getString(R.string.voice_capture_nothing_saved))
        return lines.joinToString("\n\n")
    }

    private fun simpleWatcher(onChanged: () -> Unit): TextWatcher =
        object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

            override fun afterTextChanged(s: Editable?) = onChanged()
        }
}
