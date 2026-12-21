package com.notcherry.lfm3pocket

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/** Blocking Mirage describe seam; production wraps [CactusMirageBridge]. */
fun interface MirageDescriber {
    fun describe(
        rgb: ByteArray,
        width: Int,
        height: Int,
        optionsJson: String,
        language: String,
    ): MirageDescribeResult
}

enum class PerceptionOutcome {
    INSERTED, DUPLICATE, UNAVAILABLE, ERROR, SKIPPED_USER_BUSY, SKIPPED_THERMAL,
}

data class PerceptionPass(
    val outcome: PerceptionOutcome,
    val describeMs: Long,
    val recordBytes: Int,
    val ledgerTokens: Int,
    val thermalStatus: String,
    val gateHint: FrameHint,
    val coalesced: Boolean,
    val observationSeq: Long?,
    /** Entered/left/text-changed vs the previous inserted pass (PR5). */
    val diffEvents: List<SceneDiffEvent> = emptyList(),
)

/**
 * Perception loop (issue #583 PR2): gate keyframe -> Mirage describe
 * (scene/objects/text, locale language, no reasoning) -> scene ledger.
 *
 * Lane priority: a user turn always wins. If [isUserBusy] is true when a
 * keyframe arrives, only the newest keyframe is kept pending (coalescing)
 * and perception runs when [onLaneIdle] is called or the next keyframe
 * arrives on an idle lane. A describe already running is one batch and is
 * never preempted mid-call, but cancellation stops the ledger write.
 * The perception path has no tool access; ledger text stays untrusted.
 */
@Suppress("LongParameterList", "TooGenericExceptionCaught") // Wiring seams for tests; production factory below.
class MiragePerceptionLoop(
    private val scope: CoroutineScope,
    private val describer: MirageDescriber,
    private val repository: SceneLedgerRepository,
    private val conversationId: String,
    private val sessionId: String,
    private val languageTag: () -> String,
    private val isUserBusy: () -> Boolean,
    private val thermalStatus: () -> String = { "unknown" },
    private val onPass: (PerceptionPass) -> Unit = { pass ->
        Log.i(TAG, "perception " + pass.outcome + " describeMs=" + pass.describeMs +
            " tokens=" + pass.ledgerTokens + " thermal=" + pass.thermalStatus)
    },
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    /** Optional PR5 tracking; null keeps pre-PR5 behaviour byte-identical. */
    private val tracker: ObjectTracker? = null,
    /** Optional PR5 thermal duty cycle; null means no thermal throttling. */
    private val thermalGate: ThermalDutyGate? = null,
) {
    private val lock = Any()
    private var job: Job? = null
    private var pending: MirageKeyframe? = null
    // Bumped by cancel(); a pass captures it at start and must not write
    // after it moves. Needed because an inline dispatcher can run the
    // describe before launch() returns and job is assigned.
    private var generation: Long = 0
    private var previousTextLines: List<String> = emptyList()

    var passesCompleted: Long = 0
        private set

    /**
     * Most recent successfully described record (issue #583 PR4): the detail
     * ROI is computed from its boxes, which the scene ledger deliberately
     * does not persist. RAM-only, overwritten per pass, never written out.
     */
    @Volatile
    var lastRecord: MirageRecord? = null
        private set

    /** Offers a gate keyframe; coalesces to the newest while busy/running. */
    fun submit(keyframe: MirageKeyframe) {
        synchronized(lock) {
            if (job?.isActive == true || isUserBusy()) {
                pending = keyframe
                if (isUserBusy() && job?.isActive != true) {
                    onPass(skipped(keyframe))
                }
                return
            }
            startLocked(keyframe)
        }
    }

    /** Call when the user lane goes idle so a coalesced keyframe can run. */
    fun onLaneIdle() {
        synchronized(lock) {
            if (job?.isActive == true || isUserBusy()) return
            val next = pending ?: return
            pending = null
            startLocked(next)
        }
    }

    fun cancel() {
        synchronized(lock) {
            pending = null
            generation++
            job?.cancel()
            job = null
            // Tracks are per camera session; a reused loop must not carry
            // identities across sessions. The thermal gate deliberately
            // keeps its heat-paused state: the device is still hot.
            tracker?.reset()
            previousTextLines = emptyList()
        }
    }

    private fun startLocked(keyframe: MirageKeyframe) {
        val gen = generation
        job = scope.launch(dispatcher) {
            try {
                process(keyframe, gen)
            } finally {
                synchronized(lock) {
                    job = null
                    val next = pending
                    if (next != null && !isUserBusy()) {
                        pending = null
                        startLocked(next)
                    }
                }
            }
        }
    }

    private suspend fun process(keyframe: MirageKeyframe, gen: Long) {
        // Thermal duty cycle (PR5): a heat-paused or too-soon keyframe is
        // dropped, not queued; the next keyframe re-evaluates the gate.
        val gate = thermalGate
        if (gate != null && !gate.mayRun(ThermalLevel.fromLabel(thermalStatus()), clockMs())) {
            passesCompleted++
            onPass(basePass(PerceptionOutcome.SKIPPED_THERMAL, keyframe, 0))
            return
        }
        gate?.onPassStarted(clockMs())
        val options = MirageDescribeOptions(
            sections = listOf("scene", "objects", "text"),
        ).toJsonString()
        val started = clockMs()
        val result = try {
            describer.describe(
                keyframe.rgb.packedRgb,
                keyframe.rgb.width,
                keyframe.rgb.height,
                options,
                languageTag(),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            MirageDescribeResult.Error(failure.message ?: "describe failed")
        }
        val describeMs = (clockMs() - started).coerceAtLeast(0)
        coroutineContext.ensureActive()
        synchronized(lock) {
            if (gen != generation) throw CancellationException("perception cancelled")
        }
        val pass = when (result) {
            is MirageDescribeResult.Success -> appendPass(result.record, keyframe, describeMs)
            is MirageDescribeResult.Unavailable -> basePass(
                PerceptionOutcome.UNAVAILABLE, keyframe, describeMs,
            )
            is MirageDescribeResult.Error -> basePass(
                PerceptionOutcome.ERROR, keyframe, describeMs,
            )
        }
        passesCompleted++
        onPass(pass)
    }

    private fun appendPass(
        record: MirageRecord,
        keyframe: MirageKeyframe,
        describeMs: Long,
    ): PerceptionPass {
        val appended = repository.append(
            conversationId = conversationId,
            sessionId = sessionId,
            record = record,
            hint = keyframe.event.metrics.hint,
            frameHash = keyframe.event.metrics.dHash,
            nowMs = clockMs(),
        )
        // Only an inserted observation owns the ROI boxes; a duplicate pass
        // must not pair new boxes with the older ledger entry's OCR lines.
        if (appended is SceneAppendResult.Inserted) lastRecord = record
        val summary = SceneLedger.summaryFor(record)
        val textJson = SceneLedger.extractedTextJson(record)
        // Tracking/diff only on inserted passes: a deduped pass recorded
        // nothing new, so it must not age tracks or emit entered/left.
        val diffEvents = if (tracker != null && appended is SceneAppendResult.Inserted) {
            val update = tracker.update(record.objects, clockMs())
            val currentText = record.text.map { it.text }
            val events = SceneDiff.fromUpdate(update, previousTextLines, currentText)
            previousTextLines = currentText
            events
        } else {
            emptyList()
        }
        return PerceptionPass(
            outcome = if (appended is SceneAppendResult.Inserted) {
                PerceptionOutcome.INSERTED
            } else {
                PerceptionOutcome.DUPLICATE
            },
            describeMs = describeMs,
            recordBytes = summary.length + textJson.length,
            ledgerTokens = SceneLedger.tokenEstimate(summary) +
                SceneLedger.tokenEstimate(textJson),
            thermalStatus = thermalStatus(),
            gateHint = keyframe.event.metrics.hint,
            coalesced = keyframe.event.coalesced,
            observationSeq = when (appended) {
                is SceneAppendResult.Inserted -> appended.observation.seq
                is SceneAppendResult.Duplicate -> appended.existingSeq
            },
            diffEvents = diffEvents,
        )
    }

    private fun skipped(keyframe: MirageKeyframe): PerceptionPass =
        basePass(PerceptionOutcome.SKIPPED_USER_BUSY, keyframe, 0)

    private fun basePass(
        outcome: PerceptionOutcome,
        keyframe: MirageKeyframe,
        describeMs: Long,
    ): PerceptionPass = PerceptionPass(
        outcome = outcome,
        describeMs = describeMs,
        recordBytes = 0,
        ledgerTokens = 0,
        thermalStatus = thermalStatus(),
        gateHint = keyframe.event.metrics.hint,
        coalesced = keyframe.event.coalesced,
        observationSeq = null,
    )

    companion object {
        private const val TAG = "MiragePerception"

        /** Production describer over the JNI bridge for a resolved model path. */
        fun bridgeDescriber(modelPath: () -> String): MirageDescriber =
            MirageDescriber { rgb, width, height, optionsJson, language ->
                CactusMirageBridge.describe(modelPath(), rgb, width, height, optionsJson, language, "")
            }
    }
}
