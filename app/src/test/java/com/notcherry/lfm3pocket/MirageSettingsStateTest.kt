package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MirageSettingsStateTest {
    @Test
    fun unavailableRuntimeWinsOverMissingModelButDownloadStaysUsable() {
        val state = MirageSettingsState.compute(
            downloading = false,
            hasPath = false,
            storeReady = false,
            runtimeAvailable = false,
        )
        assertEquals(MirageStatusKind.UNAVAILABLE, state.status)
        assertTrue(state.downloadEnabled)
        assertTrue(state.pickEnabled)
        assertFalse(state.clearEnabled)
    }

    @Test
    fun missingReadyAndDownloadingStates() {
        assertEquals(
            MirageStatusKind.MISSING,
            MirageSettingsState.compute(false, false, false, true).status,
        )
        val ready = MirageSettingsState.compute(false, true, true, true)
        assertEquals(MirageStatusKind.READY, ready.status)
        assertFalse(ready.downloadEnabled)
        assertTrue(ready.clearEnabled)
        val downloading = MirageSettingsState.compute(true, false, false, true)
        assertEquals(MirageStatusKind.DOWNLOADING, downloading.status)
        assertTrue(downloading.cancelVisible)
        assertTrue(downloading.cancelEnabled)
        assertFalse(downloading.downloadEnabled)
        assertFalse(downloading.pickEnabled)
    }
}
