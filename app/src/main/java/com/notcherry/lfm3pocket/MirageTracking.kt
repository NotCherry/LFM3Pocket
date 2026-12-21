@file:Suppress(
    "ReturnCount", "LoopWithTooManyJumpStatements", "LongParameterList",
)
package com.notcherry.lfm3pocket

import kotlin.math.max
import kotlin.math.min

/**
 * Object tracking for Mirage perception passes (issue #583 PR5).
 *
 * Pure logic, no Android/Room: the caller feeds each pass's [MirageObject]s
 * and gets back stable track ids. Mirage's own per-record ids restart every
 * pass (and duplicate in the wild), so identity here is earned by matching:
 * same normalised name plus bounding-box overlap (IoU) at or above
 * [ObjectTracker.MIN_IOU]. A detection without a box can only continue a
 * track when the name is unambiguous on both sides; otherwise it starts a
 * new track rather than guessing which instance it is.
 *
 * Track ids are monotonic within a tracker instance and never reused, even
 * after a track leaves, so a cited `TRK-<id>` can never silently change
 * meaning mid-session. A track that stops being seen coasts for
 * [ObjectTracker.MAX_MISSED_PASSES] passes (one occluded/blurry keyframe
 * must not flap entered/left events) and only then is reported as left.
 */
data class TrackedObject(
    val trackId: Long,
    val name: String,
    val bbox: MirageBox?,
    val score: Double?,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val hits: Int,
    val missedPasses: Int,
) {
    val trackLabel: String get() = "TRK-$trackId"
    val coasting: Boolean get() = missedPasses > 0
}

data class TrackingUpdate(
    /** All live tracks after this pass, coasting ones included, by id. */
    val tracks: List<TrackedObject>,
    /** Tracks first seen in this pass. */
    val entered: List<TrackedObject>,
    /** Tracks whose coast grace ran out in this pass. */
    val left: List<TrackedObject>,
)

object MirageBoxGeometry {
    /** Intersection-over-union of two 0..1000 normalised boxes, 0.0..1.0. */
    fun iou(a: MirageBox, b: MirageBox): Double {
        val width = min(a.right, b.right) - max(a.left, b.left)
        val height = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (width <= 0 || height <= 0) return 0.0
        val intersection = width.toDouble() * height.toDouble()
        val union = area(a) + area(b) - intersection
        return if (union <= 0.0) 0.0 else (intersection / union).coerceIn(0.0, 1.0)
    }

    fun area(box: MirageBox): Double {
        val width = (box.right - box.left).coerceAtLeast(0)
        val height = (box.bottom - box.top).coerceAtLeast(0)
        return width.toDouble() * height.toDouble()
    }
}

/** Name identity for matching: case/space/punctuation-insensitive, no stemming. */
fun normalisedObjectName(name: String): String =
    name.lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")

class ObjectTracker(
    private val minIou: Double = MIN_IOU,
    private val maxMissedPasses: Int = MAX_MISSED_PASSES,
    private val maxTracks: Int = MAX_TRACKS,
) {
    private var nextTrackId: Long = 1L
    private val live = LinkedHashMap<Long, TrackedObject>()

    init {
        require(minIou in 0.0..1.0)
        require(maxMissedPasses >= 0)
        require(maxTracks >= 1)
    }

    /** Live tracks (coasting included), by id. */
    fun tracks(): List<TrackedObject> = live.values.sortedBy { it.trackId }

    /** Drops all tracks; ids keep counting up so labels are never reused. */
    fun reset() {
        live.clear()
    }

    @Synchronized
    fun update(detections: List<MirageObject>, nowMs: Long): TrackingUpdate {
        val named = detections.filter { normalisedObjectName(it.name).isNotEmpty() }
        val matched = match(named)
        val entered = ArrayList<TrackedObject>()
        val seenIds = HashSet<Long>()
        named.forEachIndexed { index, detection ->
            val trackId = matched[index]
            if (trackId == null) {
                val fresh = TrackedObject(
                    trackId = nextTrackId++,
                    name = detection.name.trim(),
                    bbox = detection.bbox,
                    score = detection.score,
                    firstSeenMs = nowMs,
                    lastSeenMs = nowMs,
                    hits = 1,
                    missedPasses = 0,
                )
                live[fresh.trackId] = fresh
                entered.add(fresh)
                seenIds.add(fresh.trackId)
            } else {
                val previous = live.getValue(trackId)
                live[trackId] = previous.copy(
                    name = detection.name.trim(),
                    bbox = detection.bbox ?: previous.bbox,
                    score = detection.score ?: previous.score,
                    lastSeenMs = nowMs,
                    hits = previous.hits + 1,
                    missedPasses = 0,
                )
                seenIds.add(trackId)
            }
        }
        val left = ageUnseen(seenIds)
        evictOverflow(left, entered)
        return TrackingUpdate(tracks(), entered, left)
    }

    /**
     * Greedy best-first assignment detection-index -> trackId. Boxed pairs
     * compete on IoU; boxless pairs only match when the normalised name is
     * unique among unmatched tracks and unmatched detections.
     */
    private fun match(detections: List<MirageObject>): Map<Int, Long> {
        data class Candidate(val detectionIndex: Int, val trackId: Long, val iou: Double)

        val candidates = ArrayList<Candidate>()
        detections.forEachIndexed { index, detection ->
            val box = detection.bbox ?: return@forEachIndexed
            val name = normalisedObjectName(detection.name)
            for (track in live.values) {
                val trackBox = track.bbox ?: continue
                if (normalisedObjectName(track.name) != name) continue
                val iou = MirageBoxGeometry.iou(box, trackBox)
                if (iou >= minIou) candidates.add(Candidate(index, track.trackId, iou))
            }
        }
        candidates.sortWith(
            compareByDescending<Candidate> { it.iou }
                .thenBy { it.trackId }
                .thenBy { it.detectionIndex },
        )
        val assigned = HashMap<Int, Long>()
        val usedTracks = HashSet<Long>()
        for (candidate in candidates) {
            if (candidate.detectionIndex in assigned || candidate.trackId in usedTracks) continue
            assigned[candidate.detectionIndex] = candidate.trackId
            usedTracks.add(candidate.trackId)
        }
        matchBoxless(detections, assigned, usedTracks)
        return assigned
    }

    private fun matchBoxless(
        detections: List<MirageObject>,
        assigned: MutableMap<Int, Long>,
        usedTracks: MutableSet<Long>,
    ) {
        val openDetections = detections.indices.filter { it !in assigned }
        val openTracks = live.values.filter { it.trackId !in usedTracks }
        for (index in openDetections) {
            val detection = detections[index]
            // A boxed detection that failed IoU is a moved/new instance,
            // never a name-only continuation of a boxed track.
            if (detection.bbox != null && openTracks.any { it.bbox != null }) {
                val boxedSameName = openTracks.any {
                    it.bbox != null &&
                        normalisedObjectName(it.name) == normalisedObjectName(detection.name)
                }
                if (boxedSameName) continue
            }
            val name = normalisedObjectName(detection.name)
            val sameNameDetections = openDetections.count {
                normalisedObjectName(detections[it].name) == name
            }
            val sameNameTracks = openTracks.filter {
                normalisedObjectName(it.name) == name && it.trackId !in usedTracks
            }
            if (sameNameDetections == 1 && sameNameTracks.size == 1) {
                assigned[index] = sameNameTracks.single().trackId
                usedTracks.add(sameNameTracks.single().trackId)
            }
        }
    }

    private fun ageUnseen(seenIds: Set<Long>): MutableList<TrackedObject> {
        val left = ArrayList<TrackedObject>()
        val iterator = live.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key in seenIds) continue
            val aged = entry.value.copy(missedPasses = entry.value.missedPasses + 1)
            if (aged.missedPasses > maxMissedPasses) {
                iterator.remove()
                left.add(aged)
            } else {
                entry.setValue(aged)
            }
        }
        return left
    }

    /** Hardening cap: a pathological scene cannot grow tracker state forever. */
    private fun evictOverflow(
        left: MutableList<TrackedObject>,
        entered: MutableList<TrackedObject>,
    ) {
        while (live.size > maxTracks) {
            val victim = live.values.minWithOrNull(
                compareByDescending<TrackedObject> { it.missedPasses }
                    .thenBy { it.hits }
                    .thenBy { it.lastSeenMs }
                    .thenByDescending { it.trackId },
            ) ?: return
            live.remove(victim.trackId)
            // Evicted in the pass it entered: it never became visible state,
            // so report neither entered nor left for it.
            if (!entered.removeAll { it.trackId == victim.trackId }) {
                left.add(victim)
            }
        }
    }

    companion object {
        const val MIN_IOU = 0.30
        const val MAX_MISSED_PASSES = 2
        const val MAX_TRACKS = 64
    }
}
