package com.notcherry.lfm3pocket

/**
 * Façade over [FlatTranscriptFormatter] for [ChatSnapshot] callers (U04/U05).
 * Canonical formatting rules live in the Kotlin formatter; this only adapts the snapshot.
 */
object FlatTranscript {
    @JvmStatic
    fun format(snapshot: ChatSnapshot?): String = FlatTranscriptFormatter.formatSnapshot(snapshot)
}
