package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneLedgerDiffTest {
    private fun track(id: Long, name: String, missed: Int = 0): TrackedObject =
        TrackedObject(id, name, MirageBox(0, 0, 10, 10), 0.9, 0L, 0L, 1, missed)

    @Test
    fun enteredLeftAndTextChangedInDeterministicOrder() {
        val events = SceneDiff.between(
            previousTracks = listOf(track(1, "mug"), track(2, "laptop")),
            currentTracks = listOf(track(1, "mug"), track(3, "keys")),
            previousText = listOf("TOTAL 12.50"),
            currentText = listOf("TOTAL 13.00"),
        )
        assertEquals(3, events.size)
        assertEquals("keys", (events[0] as SceneDiffEvent.Entered).track.name)
        assertEquals("laptop", (events[1] as SceneDiffEvent.Left).track.name)
        val text = events[2] as SceneDiffEvent.TextChanged
        assertEquals(listOf("TOTAL 13.00"), text.addedLines)
        assertEquals(listOf("TOTAL 12.50"), text.removedLines)
    }

    @Test
    fun coastingTrackIsNotLeftYet() {
        val events = SceneDiff.between(
            previousTracks = listOf(track(1, "mug")),
            currentTracks = listOf(track(1, "mug", missed = 1)),
            previousText = emptyList(),
            currentText = emptyList(),
        )
        assertTrue(events.isEmpty())
    }

    @Test
    fun firstSnapshotReportsEnteredAndText() {
        val events = SceneDiff.between(
            previous = null,
            current = SceneSnapshot(listOf(track(1, "mug")), listOf("EXIT"), 5L),
        )
        assertEquals(2, events.size)
        assertTrue(events[0] is SceneDiffEvent.Entered)
        assertTrue(events[1] is SceneDiffEvent.TextChanged)
    }

    @Test
    fun textReorderAndWhitespaceJitterAreNotChanges() {
        assertNull(SceneDiff.textChanged(listOf("a b", "c"), listOf(" c ", "a   b")))
        assertNull(SceneDiff.textChanged(listOf(""), listOf("   ")))
    }

    @Test
    fun duplicateLineCountChangeIsAChange() {
        val changed = SceneDiff.textChanged(listOf("SALE", "SALE"), listOf("SALE"))
        assertEquals(listOf("SALE"), changed?.removedLines)
        assertEquals(emptyList<String>(), changed?.addedLines)
    }

    @Test
    fun textEventCapsLines() {
        val many = (1..20).map { "line $it" }
        val changed = SceneDiff.textChanged(emptyList(), many)
        assertEquals(SceneDiff.MAX_TEXT_LINES_PER_EVENT, changed?.addedLines?.size)
    }

    @Test
    fun renderIsCompactAndCapped() {
        val rendered = SceneDiff.render(
            listOf(
                SceneDiffEvent.Entered(track(7, "mug")),
                SceneDiffEvent.Left(track(2, "laptop")),
                SceneDiffEvent.TextChanged(listOf("x".repeat(500)), emptyList()),
            ),
        )
        assertTrue(rendered.contains("entered: mug (TRK-7)"))
        assertTrue(rendered.contains("left: laptop (TRK-2)"))
        assertTrue(rendered.lines().all { it.length <= SceneDiff.MAX_LINE_CHARS + 8 })
        assertEquals("", SceneDiff.render(emptyList()))
    }

    @Test
    fun fromUpdateMatchesTrackerEvents() {
        val tracker = ObjectTracker(maxMissedPasses = 0)
        val first = tracker.update(
            listOf(MirageObject(1, "mug", MirageBox(0, 0, 100, 100), 0.9)),
            0L,
        )
        assertEquals(
            listOf("entered"),
            SceneDiff.fromUpdate(first, emptyList(), emptyList())
                .map { if (it is SceneDiffEvent.Entered) "entered" else "other" },
        )
        val second = tracker.update(emptyList(), 1L)
        val events = SceneDiff.fromUpdate(second, listOf("A"), listOf("B"))
        assertTrue(events[0] is SceneDiffEvent.Left)
        assertTrue(events[1] is SceneDiffEvent.TextChanged)
    }
}
