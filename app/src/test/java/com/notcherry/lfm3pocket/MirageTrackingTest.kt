package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MirageTrackingTest {
    private fun obj(
        name: String,
        box: MirageBox? = MirageBox(100, 100, 300, 300),
        score: Double? = 0.9,
    ): MirageObject = MirageObject(id = 1, name = name, bbox = box, score = score)

    @Test
    fun iouIdenticalDisjointAndPartial() {
        val box = MirageBox(0, 0, 100, 100)
        assertEquals(1.0, MirageBoxGeometry.iou(box, box), 0.0001)
        assertEquals(0.0, MirageBoxGeometry.iou(box, MirageBox(200, 200, 300, 300)), 0.0001)
        // Half-overlap: intersection 50x100, union 15000.
        assertEquals(
            5_000.0 / 15_000.0,
            MirageBoxGeometry.iou(box, MirageBox(50, 0, 150, 100)),
            0.0001,
        )
        assertEquals(0.0, MirageBoxGeometry.iou(box, MirageBox(100, 0, 200, 100)), 0.0001)
    }

    @Test
    fun stableIdAcrossPassesWithSmallMovement() {
        val tracker = ObjectTracker()
        val first = tracker.update(listOf(obj("mug")), 1_000L)
        val second = tracker.update(
            listOf(obj("Mug ", MirageBox(120, 110, 320, 310))),
            2_000L,
        )
        assertEquals(1, first.entered.size)
        assertTrue(second.entered.isEmpty())
        assertTrue(second.left.isEmpty())
        assertEquals(first.entered.single().trackId, second.tracks.single().trackId)
        assertEquals(2, second.tracks.single().hits)
        assertEquals(1_000L, second.tracks.single().firstSeenMs)
        assertEquals(2_000L, second.tracks.single().lastSeenMs)
    }

    @Test
    fun sameNameFarAwayIsNewInstanceNotTeleport() {
        val tracker = ObjectTracker()
        tracker.update(listOf(obj("chair", MirageBox(0, 0, 100, 100))), 0L)
        val second = tracker.update(listOf(obj("chair", MirageBox(800, 800, 950, 950))), 1L)
        assertEquals(1, second.entered.size)
        assertEquals(2, second.tracks.size)
    }

    @Test
    fun differentNameSameBoxDoesNotStealTrack() {
        val tracker = ObjectTracker()
        tracker.update(listOf(obj("mug")), 0L)
        val second = tracker.update(listOf(obj("bowl")), 1L)
        assertEquals(listOf("bowl"), second.entered.map { it.name })
        assertEquals(2, second.tracks.size)
    }

    @Test
    fun twoSameNameInstancesKeepSeparateIds() {
        val tracker = ObjectTracker()
        val left = MirageBox(0, 0, 100, 100)
        val right = MirageBox(800, 0, 900, 100)
        val first = tracker.update(listOf(obj("chair", left), obj("chair", right)), 0L)
        val second = tracker.update(
            listOf(obj("chair", MirageBox(810, 0, 910, 100)), obj("chair", MirageBox(10, 0, 110, 100))),
            1L,
        )
        assertTrue(second.entered.isEmpty())
        val idsByPosition = second.tracks.sortedBy { it.bbox?.left ?: 0 }.map { it.trackId }
        assertEquals(first.entered.map { it.trackId }.sorted(), idsByPosition)
    }

    @Test
    fun leftOnlyAfterCoastGraceAndIdsNeverReused() {
        val tracker = ObjectTracker(maxMissedPasses = 2)
        val first = tracker.update(listOf(obj("mug")), 0L)
        assertTrue(tracker.update(emptyList(), 1L).left.isEmpty())
        val coasting = tracker.update(emptyList(), 2L)
        assertTrue(coasting.left.isEmpty())
        assertTrue(coasting.tracks.single().coasting)
        val gone = tracker.update(emptyList(), 3L)
        assertEquals(listOf(first.entered.single().trackId), gone.left.map { it.trackId })
        val reentered = tracker.update(listOf(obj("mug")), 4L)
        assertTrue(reentered.entered.single().trackId > first.entered.single().trackId)
    }

    @Test
    fun reappearingWithinGraceKeepsId() {
        val tracker = ObjectTracker(maxMissedPasses = 2)
        val first = tracker.update(listOf(obj("mug")), 0L)
        tracker.update(emptyList(), 1L)
        val back = tracker.update(listOf(obj("mug")), 2L)
        assertTrue(back.entered.isEmpty())
        assertEquals(first.entered.single().trackId, back.tracks.single().trackId)
        assertEquals(0, back.tracks.single().missedPasses)
    }

    @Test
    fun boxlessDetectionContinuesOnlyWhenUnambiguous() {
        val tracker = ObjectTracker()
        tracker.update(listOf(obj("mug", box = null)), 0L)
        val continued = tracker.update(listOf(obj("mug", box = null)), 1L)
        assertTrue(continued.entered.isEmpty())

        val ambiguous = ObjectTracker()
        ambiguous.update(
            listOf(obj("chair", MirageBox(0, 0, 100, 100)), obj("chair", MirageBox(800, 0, 900, 100))),
            0L,
        )
        val guessed = ambiguous.update(listOf(obj("chair", box = null)), 1L)
        assertEquals(1, guessed.entered.size)
    }

    @Test
    fun blankNamesIgnoredAndTrackCapEvicts() {
        val tracker = ObjectTracker(maxTracks = 2)
        val update = tracker.update(
            listOf(
                obj("  "),
                obj("a", MirageBox(0, 0, 50, 50)),
                obj("b", MirageBox(100, 0, 150, 50)),
                obj("c", MirageBox(200, 0, 250, 50)),
            ),
            0L,
        )
        assertEquals(2, update.tracks.size)
        assertEquals(listOf("a", "b"), update.tracks.map { it.name })
        assertTrue(update.left.isEmpty())
    }

    @Test
    fun resetClearsTracksButNotIdCounter() {
        val tracker = ObjectTracker()
        val first = tracker.update(listOf(obj("mug")), 0L)
        tracker.reset()
        assertTrue(tracker.tracks().isEmpty())
        val second = tracker.update(listOf(obj("mug")), 1L)
        assertTrue(second.entered.single().trackId > first.entered.single().trackId)
    }
}
