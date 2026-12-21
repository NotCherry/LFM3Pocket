package com.notcherry.lfm3pocket

/**
 * Scene-ledger diff events (issue #583 PR5): what changed between two
 * perception passes, in deterministic order — entered, left, text changed.
 *
 * Pure logic. Object identity comes from [ObjectTracker] track ids, never
 * from Mirage's per-record ids. Text is compared as a multiset of normalised
 * lines, so a line appearing twice and then once is a change, while pure
 * reordering or whitespace jitter is not. Rendered lines are plain data:
 * callers putting them in a prompt must escape them and keep the untrusted
 * camera-data label (see [ScenePromptSlice]).
 */
sealed class SceneDiffEvent {
    data class Entered(val track: TrackedObject) : SceneDiffEvent()
    data class Left(val track: TrackedObject) : SceneDiffEvent()
    data class TextChanged(
        val addedLines: List<String>,
        val removedLines: List<String>,
    ) : SceneDiffEvent()
}

/** One pass worth of diffable scene state. */
data class SceneSnapshot(
    val tracks: List<TrackedObject>,
    val textLines: List<String>,
    val atMs: Long,
) {
    companion object {
        fun of(update: TrackingUpdate, record: MirageRecord, atMs: Long): SceneSnapshot =
            SceneSnapshot(
                // Coasting tracks are still "present" until grace runs out;
                // the tracker reports them via Left exactly once.
                tracks = update.tracks,
                textLines = record.text.map { it.text },
                atMs = atMs,
            )
    }
}

object SceneDiff {
    const val MAX_TEXT_LINES_PER_EVENT = 8
    const val MAX_LINE_CHARS = 120
    const val MAX_NAME_CHARS = 48

    fun between(previous: SceneSnapshot?, current: SceneSnapshot): List<SceneDiffEvent> {
        if (previous == null) {
            val events = ArrayList<SceneDiffEvent>()
            current.tracks.filter { !it.coasting }
                .sortedBy { it.trackId }
                .forEach { events.add(SceneDiffEvent.Entered(it)) }
            textChanged(emptyList(), current.textLines)?.let { events.add(it) }
            return events
        }
        return between(previous.tracks, current.tracks, previous.textLines, current.textLines)
    }

    fun between(
        previousTracks: List<TrackedObject>,
        currentTracks: List<TrackedObject>,
        previousText: List<String>,
        currentText: List<String>,
    ): List<SceneDiffEvent> {
        val events = ArrayList<SceneDiffEvent>()
        val previousIds = previousTracks.map { it.trackId }.toSet()
        val currentIds = currentTracks.map { it.trackId }.toSet()
        currentTracks.filter { it.trackId !in previousIds && !it.coasting }
            .sortedBy { it.trackId }
            .forEach { events.add(SceneDiffEvent.Entered(it)) }
        previousTracks.filter { it.trackId !in currentIds }
            .sortedBy { it.trackId }
            .forEach { events.add(SceneDiffEvent.Left(it)) }
        textChanged(previousText, currentText)?.let { events.add(it) }
        return events
    }

    /**
     * Events straight from a tracker update plus the pass's text, for callers
     * that keep the previous text lines themselves. Equivalent to [between]
     * when [previousText] is the prior pass's lines.
     */
    fun fromUpdate(
        update: TrackingUpdate,
        previousText: List<String>,
        currentText: List<String>,
    ): List<SceneDiffEvent> {
        val events = ArrayList<SceneDiffEvent>()
        update.entered.sortedBy { it.trackId }
            .forEach { events.add(SceneDiffEvent.Entered(it)) }
        update.left.sortedBy { it.trackId }
            .forEach { events.add(SceneDiffEvent.Left(it)) }
        textChanged(previousText, currentText)?.let { events.add(it) }
        return events
    }

    /** Multiset line diff, or null when nothing but order/whitespace moved. */
    fun textChanged(
        previousText: List<String>,
        currentText: List<String>,
    ): SceneDiffEvent.TextChanged? {
        val previous = previousText.mapNotNull { normalisedLine(it) }
        val current = currentText.mapNotNull { normalisedLine(it) }
        val added = multisetMinus(current, previous)
        val removed = multisetMinus(previous, current)
        if (added.isEmpty() && removed.isEmpty()) return null
        return SceneDiffEvent.TextChanged(
            addedLines = added.take(MAX_TEXT_LINES_PER_EVENT),
            removedLines = removed.take(MAX_TEXT_LINES_PER_EVENT),
        )
    }

    /** One compact line per event, capped; empty string for no events. */
    fun render(events: List<SceneDiffEvent>): String =
        events.joinToString("\n") { event ->
            when (event) {
                is SceneDiffEvent.Entered ->
                    "entered: ${cappedName(event.track)} (${event.track.trackLabel})"
                is SceneDiffEvent.Left ->
                    "left: ${cappedName(event.track)} (${event.track.trackLabel})"
                is SceneDiffEvent.TextChanged -> buildString {
                    append("text changed")
                    event.addedLines.forEach { append("\n  + \"").append(cappedLine(it)).append('"') }
                    event.removedLines.forEach { append("\n  - \"").append(cappedLine(it)).append('"') }
                }
            }
        }

    private fun cappedName(track: TrackedObject): String =
        track.name.trim().take(MAX_NAME_CHARS)

    private fun cappedLine(line: String): String = line.take(MAX_LINE_CHARS)

    private fun normalisedLine(line: String): String? =
        line.trim().replace(Regex("\\s+"), " ").takeIf { it.isNotEmpty() }

    private fun multisetMinus(
        lines: List<String>,
        subtract: List<String>,
    ): List<String> {
        val remaining = HashMap<String, Int>()
        for (line in subtract) remaining[line] = (remaining[line] ?: 0) + 1
        val out = ArrayList<String>()
        for (line in lines) {
            val count = remaining[line] ?: 0
            if (count > 0) remaining[line] = count - 1 else out.add(line)
        }
        return out
    }
}
