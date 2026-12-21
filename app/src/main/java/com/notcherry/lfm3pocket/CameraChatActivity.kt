package com.notcherry.lfm3pocket

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.camera.view.PreviewView
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Camera chat screen (issue #583 PR3): full-bleed preview over the Mirage
 * perception loop, one state line + Stop, latest-observation chips
 * (tap = pin/show), contextual action chips, composer + push-to-talk, and a
 * freeze-frame thumbnail of the last keyframe Hanami looked at.
 *
 * The screen never runs a chat turn or a tool itself. Send/Talk finish with
 * the question plus the rendered scene slice; action chips finish with the
 * proposal parts. The host activity submits through the normal chat path
 * (tainted turn) or proposes tainted with Source.IMAGE onto the existing
 * Approve/Reject card. Permission denial or a missing Mirage model degrade
 * to text chat: the composer keeps working, the state line says why.
 * Foreground only: onStop kills camera and perception immediately.
 */
@Suppress("TooManyFunctions") // One screen: build, bind, chips, finish paths.
class CameraChatActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var stateLine: TextView
    private lateinit var chipsRow: LinearLayout
    private lateinit var actionsRow: LinearLayout
    private lateinit var input: EditText
    private lateinit var freezeView: ImageView

    private var session: MirageCameraSession? = null
    private var loop: MiragePerceptionLoop? = null
    private var repository: SceneLedgerRepository? = null
    private var observations: List<SceneObservation> = emptyList()
    // Last keyframe size, for PR4 detail-ROI geometry against loop.lastRecord.
    private var lastFrameWidth = 0
    private var lastFrameHeight = 0
    private var frontCamera = false
    private var torchOn = false
    private var wantCamera = false
    private var attachedInterfaceScale = InterfaceSize.DEFAULT
    private var attachedLanguageTag: String? = null

    private val conversationId: String
        get() = intent.getStringExtra(EXTRA_CONVERSATION_ID)?.takeIf { it.isNotBlank() }
            ?: "default"

    override fun attachBaseContext(newBase: Context) {
        attachedInterfaceScale = InterfaceSize.read(newBase)
        attachedLanguageTag = AppLanguage.selectedTag(newBase)
        super.attachBaseContext(AppLanguage.wrap(InterfaceSize.wrap(newBase)))
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        buildUi()
        if (checkSelfPermission(Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            setState(R.string.camera_chat_permission)
            return
        }
        wantCamera = true
        startCamera()
    }

    override fun onResume() {
        super.onResume()
        InterfaceSize.recreateIfChanged(this, attachedInterfaceScale)
        AppLanguage.recreateIfChanged(this, attachedLanguageTag)
        if (wantCamera && session?.running != true && !isFinishing) startCamera()
    }

    override fun onStop() {
        loop?.cancel()
        session?.stop()
        super.onStop()
    }

    override fun onDestroy() {
        loop?.cancel()
        session?.close()
        super.onDestroy()
    }

    private fun dp(n: Int): Int = (n * resources.displayMetrics.density + 0.5f).toInt()

    private fun setState(resId: Int) {
        stateLine.setText(resId)
    }

    private fun startCamera() {
        val modelPath = RuntimePreferences(this).cactusMirageModelPath()
        val modelReady = modelPath.isNotBlank() && File(modelPath).isFile
        if (modelReady && loop == null) startPerception(modelPath)
        if (session == null) {
            session = MirageCameraSession(
                onKeyframe = { keyframe -> onKeyframe(keyframe) },
                onError = { runOnUiThread { setState(R.string.camera_chat_unavailable) } },
            )
        }
        session?.start(this, this, previewView, frontCamera)
        setState(
            if (modelReady) R.string.camera_chat_watching else R.string.camera_chat_no_model,
        )
    }

    private fun startPerception(modelPath: String) {
        val database = HistoryDatabase.get(this)
        val repo = SceneLedgerRepository(database.sceneLedger())
        repository = repo
        lifecycleScope.launch(Dispatchers.IO) {
            // Scene rows FK to the conversation; ensure it exists pre-turn.
            if (database.history().conversation(conversationId) == null) {
                val now = System.currentTimeMillis()
                database.history().insertConversation(
                    HistoryConversation(conversationId, "Hanami", now, now),
                )
            }
            refreshObservations()
        }
        loop = MiragePerceptionLoop(
            scope = lifecycleScope,
            describer = MiragePerceptionLoop.bridgeDescriber { modelPath },
            repository = repo,
            conversationId = conversationId,
            sessionId = UUID.randomUUID().toString(),
            languageTag = { AppLanguage.selectedTag(this) ?: "en" },
            isUserBusy = { false },
            thermalStatus = { DeviceResourceMonitor.sample(this).thermalState },
            tracker = ObjectTracker(),
            thermalGate = ThermalDutyGate(),
            onPass = { pass ->
                if (pass.outcome == PerceptionOutcome.INSERTED) {
                    lifecycleScope.launch(Dispatchers.IO) { refreshObservations() }
                }
            },
        )
    }

    private fun onKeyframe(keyframe: MirageKeyframe) {
        lastFrameWidth = keyframe.rgb.width
        lastFrameHeight = keyframe.rgb.height
        loop?.submit(keyframe)
        val bitmap = freezeBitmap(keyframe.rgb)
        runOnUiThread {
            freezeView.setImageBitmap(bitmap)
            freezeView.visibility = View.VISIBLE
            if (loop != null) setState(R.string.camera_chat_looking)
        }
    }

    private fun freezeBitmap(frame: RgbFrame): Bitmap {
        val pixels = IntArray(frame.width * frame.height)
        val rgb = frame.packedRgb
        for (i in pixels.indices) {
            val offset = i * 3
            pixels[i] = (0xFF shl 24) or
                ((rgb[offset].toInt() and 0xFF) shl 16) or
                ((rgb[offset + 1].toInt() and 0xFF) shl 8) or
                (rgb[offset + 2].toInt() and 0xFF)
        }
        return Bitmap.createBitmap(pixels, frame.width, frame.height, Bitmap.Config.ARGB_8888)
    }

    /** IO-thread refresh of the live ledger view, then repaint chips. */
    private suspend fun refreshObservations() {
        val repo = repository ?: return
        val live = repo.liveObservations(conversationId, System.currentTimeMillis())
        withContext(Dispatchers.Main) {
            observations = live
            renderChips()
            if (loop != null) setState(R.string.camera_chat_watching)
        }
    }

    private fun renderChips() {
        chipsRow.removeAllViews()
        for (observation in observations.takeLast(MAX_CHIPS)) {
            val chip = Button(this)
            chip.text = observation.obsId + " " + observation.summary.take(24)
            chip.contentDescription = observation.obsId + " " + observation.summary
            StillwaterUi.quietPill(chip, observation.pinned)
            chip.minimumHeight = InterfaceSize.minTouchPx(this)
            chip.setOnClickListener { togglePin(observation) }
            chipsRow.addView(chip, rowParams())
        }
        actionsRow.removeAllViews()
        for (action in SceneActions.available(observations.lastOrNull())) {
            val chip = Button(this)
            chip.setText(
                when (action) {
                    SceneActions.Action.SAVE_NOTE -> R.string.camera_chat_save_note
                    SceneActions.Action.REMIND -> R.string.camera_chat_remind
                    SceneActions.Action.ADD_TO_CALENDAR -> R.string.camera_chat_calendar
                },
            )
            StillwaterUi.outlined(chip)
            chip.minimumHeight = InterfaceSize.minTouchPx(this)
            chip.setOnClickListener { finishWithAction(action) }
            actionsRow.addView(chip, rowParams())
        }
    }

    private fun rowParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { marginEnd = dp(8) }

    private fun togglePin(observation: SceneObservation) {
        stateLine.text = observation.summary
        val dao = HistoryDatabase.get(this).sceneLedger()
        lifecycleScope.launch(Dispatchers.IO) {
            val pinned = !observation.pinned
            val expires = if (pinned) {
                Long.MAX_VALUE / 2
            } else {
                System.currentTimeMillis() + SceneLedger.DEFAULT_TTL_MS
            }
            dao.setPinned(observation.id, pinned, expires)
            refreshObservations()
            withContext(Dispatchers.Main) {
                stateLine.text = getString(
                    if (pinned) R.string.camera_chat_pinned else R.string.camera_chat_unpinned,
                    observation.obsId,
                )
            }
        }
    }

    private fun sceneSlice(): String = ScenePromptSlice.render(observations)

    private fun finishWithQuestion(voice: Boolean) {
        val question = input.text.toString().trim()
        if (!voice && question.isEmpty() && observations.isEmpty()) return
        setResult(
            RESULT_OK,
            Intent()
                .putExtra(EXTRA_QUESTION, question)
                .putExtra(EXTRA_SCENE_SLICE, sceneSlice())
                .putExtra(EXTRA_VOICE, voice),
        )
        finish()
    }

    @Suppress("CyclomaticComplexMethod") // Action chip dispatch, one branch per chip kind.
    private fun finishWithAction(action: SceneActions.Action) {
        val latest = observations.lastOrNull() ?: return
        val edited = input.text.toString()
        val request = SceneActions.requestFor(action, latest, edited) ?: return
        // PR4 detail/note prep: ROI from the last record's boxes, structured
        // Markdown draft, cross-check verdict. Until the Omni crop reading
        // lands, the draft is the Mirage OCR itself (see MirageDetailNoteFlow)
        // and the ROI/CER extras are the contract for that detail pass.
        // A user edit in the composer is never restructured.
        val ocrLines = ScenePromptSlice.extractedLines(latest)
        val prep = MirageDetailNoteFlow.prepare(
            record = loop?.lastRecord,
            frameWidth = lastFrameWidth,
            frameHeight = lastFrameHeight,
            transcriptionRaw = edited.trim().ifEmpty { ocrLines.joinToString("\n") },
            mirageOcrLines = ocrLines,
            reference = LocalDate.now(),
        )
        val usePrepDraft = prep != null && edited.isBlank() &&
            action == SceneActions.Action.SAVE_NOTE
        val start = prep?.startEpochSec()
            ?: (request.arguments["when_epoch_sec"] as? Number)?.toLong()
            ?: (request.arguments["start_epoch_sec"] as? Number)?.toLong()
        setResult(
            RESULT_OK,
            Intent()
                .putExtra(EXTRA_ACTION, action.name)
                .putExtra(
                    EXTRA_ACTION_TITLE,
                    if (usePrepDraft) {
                        prep?.title ?: ""
                    } else {
                        request.arguments["title"] as? String ?: ""
                    },
                )
                .putExtra(
                    EXTRA_ACTION_CONTENT,
                    if (usePrepDraft) {
                        prep?.markdown ?: ""
                    } else {
                        (request.arguments["content"] as? String)
                            ?: (request.arguments["body"] as? String)
                            ?: (request.arguments["notes"] as? String)
                            ?: ""
                    },
                )
                .putExtra(EXTRA_ACTION_START_EPOCH_SEC, start ?: -1L)
                .putExtra(EXTRA_DETAIL_ROI, prep?.roi?.encode() ?: "")
                .putExtra(EXTRA_DETAIL_CER, prep?.crossCheck?.cer ?: -1.0)
                .putExtra(
                    EXTRA_DETAIL_VERDICT,
                    prep?.crossCheck?.verdict?.name ?: "",
                ),
        )
        finish()
    }

    private fun stopAndClose() {
        wantCamera = false
        loop?.cancel()
        session?.stop()
        setState(R.string.camera_chat_paused)
        finish()
    }

    @Suppress("LongMethod") // View construction for one screen, top to bottom.
    private fun buildUi() {
        val root = FrameLayout(this)
        root.setBackgroundColor(StillwaterUi.SURFACE)

        previewView = PreviewView(this)
        previewView.id = R.id.camera_chat_preview
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
        previewView.contentDescription = getString(R.string.camera_chat_preview_cd)
        previewView.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                session?.focusAt(previewView, event.x, event.y)
            }
            true
        }
        root.addView(
            previewView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        val overlay = LinearLayout(this)
        overlay.orientation = LinearLayout.VERTICAL
        overlay.setPadding(dp(28), dp(16), dp(28), dp(16))
        StillwaterUi.applySystemAndImeInsets(this, overlay, 0, 0, 0, 0)

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        stateLine = TextView(this)
        stateLine.id = R.id.camera_chat_state
        stateLine.setTextColor(StillwaterUi.INK)
        stateLine.textSize = 15f
        stateLine.typeface = StillwaterUi.sansMedium(this)
        top.addView(
            stateLine,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        val stop = Button(this)
        stop.id = R.id.camera_chat_stop
        stop.setText(R.string.camera_chat_stop)
        StillwaterUi.quiet(stop)
        stop.minimumHeight = InterfaceSize.minTouchPx(this)
        stop.setOnClickListener { stopAndClose() }
        top.addView(stop)
        overlay.addView(top)

        overlay.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))

        freezeView = ImageView(this)
        freezeView.id = R.id.camera_chat_freeze
        freezeView.contentDescription = getString(R.string.camera_chat_freeze_cd)
        freezeView.scaleType = ImageView.ScaleType.CENTER_CROP
        freezeView.visibility = View.GONE
        val freezeParams = LinearLayout.LayoutParams(dp(96), dp(72))
        freezeParams.gravity = Gravity.END
        freezeParams.bottomMargin = dp(8)
        overlay.addView(freezeView, freezeParams)

        chipsRow = LinearLayout(this)
        chipsRow.id = R.id.camera_chat_chips
        chipsRow.orientation = LinearLayout.HORIZONTAL
        overlay.addView(scrollRow(chipsRow))

        actionsRow = LinearLayout(this)
        actionsRow.id = R.id.camera_chat_actions
        actionsRow.orientation = LinearLayout.HORIZONTAL
        overlay.addView(scrollRow(actionsRow))

        val controls = LinearLayout(this)
        controls.orientation = LinearLayout.HORIZONTAL
        val torch = Button(this)
        torch.id = R.id.camera_chat_torch
        torch.setText(R.string.camera_chat_torch)
        StillwaterUi.quiet(torch)
        torch.minimumHeight = InterfaceSize.minTouchPx(this)
        torch.setOnClickListener {
            torchOn = !torchOn
            session?.setTorch(torchOn)
        }
        val flip = Button(this)
        flip.id = R.id.camera_chat_flip
        flip.setText(R.string.camera_chat_flip)
        StillwaterUi.quiet(flip)
        flip.minimumHeight = InterfaceSize.minTouchPx(this)
        flip.setOnClickListener {
            frontCamera = !frontCamera
            torchOn = false
            session?.stop()
            if (wantCamera) startCamera()
        }
        controls.addView(torch)
        controls.addView(flip)
        overlay.addView(controls)

        val composer = LinearLayout(this)
        composer.orientation = LinearLayout.HORIZONTAL
        composer.gravity = Gravity.CENTER_VERTICAL
        input = EditText(this)
        input.id = R.id.camera_chat_input
        input.hint = getString(R.string.camera_chat_hint)
        input.setTextColor(StillwaterUi.INK)
        input.setHintTextColor(StillwaterUi.MUTED)
        input.typeface = StillwaterUi.sans(this)
        input.minimumHeight = InterfaceSize.minTouchPx(this)
        composer.addView(
            input,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        val talk = Button(this)
        talk.id = R.id.camera_chat_talk
        talk.setText(R.string.camera_chat_talk)
        StillwaterUi.quiet(talk)
        talk.minimumHeight = InterfaceSize.minTouchPx(this)
        talk.setOnClickListener { finishWithQuestion(voice = true) }
        composer.addView(talk)
        val send = Button(this)
        send.id = R.id.camera_chat_send
        send.setText(R.string.send)
        StillwaterUi.primary(send)
        send.minimumHeight = InterfaceSize.minTouchPx(this)
        send.setOnClickListener { finishWithQuestion(voice = false) }
        composer.addView(send)
        overlay.addView(composer)

        root.addView(
            overlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        setContentView(root)
    }

    private fun scrollRow(row: LinearLayout): HorizontalScrollView {
        val scroll = HorizontalScrollView(this)
        scroll.isHorizontalScrollBarEnabled = false
        scroll.addView(row)
        return scroll
    }

    companion object {
        const val EXTRA_CONVERSATION_ID = "camera_chat_conversation_id"
        const val EXTRA_QUESTION = "camera_chat_question"
        const val EXTRA_SCENE_SLICE = "camera_chat_scene_slice"
        const val EXTRA_VOICE = "camera_chat_voice"
        const val EXTRA_ACTION = "camera_chat_action"
        const val EXTRA_ACTION_TITLE = "camera_chat_action_title"
        const val EXTRA_ACTION_CONTENT = "camera_chat_action_content"
        const val EXTRA_ACTION_START_EPOCH_SEC = "camera_chat_action_start_epoch_sec"
        const val EXTRA_DETAIL_ROI = "camera_chat_detail_roi"
        const val EXTRA_DETAIL_CER = "camera_chat_detail_cer"
        const val EXTRA_DETAIL_VERDICT = "camera_chat_detail_verdict"
        private const val MAX_CHIPS = 4
    }
}
