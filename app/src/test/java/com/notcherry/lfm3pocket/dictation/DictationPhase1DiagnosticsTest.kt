package com.notcherry.lfm3pocket.dictation

import com.notcherry.lfm3pocket.LocalDiagnostics
import com.notcherry.lfm3pocket.SpeechInputMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.function.LongSupplier

class DictationPhase1DiagnosticsTest {

    @Test
    fun `nemotron only auto resolves to chunked offline fallback and marks hasReadyBackend true`() {
        val resolved = OfflineSttDictationEngine.resolveOfflineWithReason(
            choice = DictationAsrChoice.AUTO,
            parakeetV3Ready = false,
            nemotronLiveAsrReady = true,
            tsttReady = false,
            whistleReady = false,
        )
        assertTrue(resolved.nemotronOfflineFallbackActive)
        assertFalse(resolved.parakeetV3Active)
        assertNull(resolved.speechBackend)
        val meta = resolved.offlineResolution
        assertNotNull(meta)
        assertEquals("nemotron_live_asr", meta!!.resolvedPackId)
        assertTrue(meta.isFallback)
        assertEquals("NEMOTRON_ONLY_READY", meta.reasonCode)

        val status = DictationAsrStatus(
            selectedChoice = DictationAsrChoice.AUTO,
            nemotronLiveAsrReady = true,
            nemotronOfflineFallbackActive = resolved.nemotronOfflineFallbackActive,
            offlineResolution = meta,
        )
        assertTrue(status.hasLiveAsrBackend)
        assertTrue(status.hasOfflineAsrBackend)
        assertTrue(status.hasAnyAsrBackend)
        assertTrue(status.hasReadyBackend)
    }

    @Test
    fun `legacy resolveActiveBackend preserves null offlineResolution for existing tests`() {
        val legacy = OfflineSttDictationEngine.resolveActiveBackend(
            choice = DictationAsrChoice.PARAKEET_V3,
            parakeetV3Ready = true,
            tsttReady = false,
            whistleReady = false,
        )
        assertEquals(OfflineSttDictationEngine.Companion.ResolvedAsrBackend(true, null), legacy)
        assertNull(legacy.offlineResolution)
    }

    @Test
    fun `explicit nemotron choice resolves exact match without fallback`() {
        val resolved = OfflineSttDictationEngine.resolveOfflineWithReason(
            choice = DictationAsrChoice.NEMOTRON_LIVE,
            parakeetV3Ready = true,
            nemotronLiveAsrReady = true,
            tsttReady = false,
            whistleReady = false,
        )
        assertTrue(resolved.nemotronOfflineFallbackActive)
        assertFalse(resolved.offlineResolution!!.isFallback)
        assertEquals("EXACT_MATCH", resolved.offlineResolution!!.reasonCode)
    }

    @Test
    fun `parakeet preferred over nemotron when both installed in auto mode`() {
        val resolved = OfflineSttDictationEngine.resolveOfflineWithReason(
            choice = DictationAsrChoice.AUTO,
            parakeetV3Ready = true,
            nemotronLiveAsrReady = true,
            tsttReady = false,
            whistleReady = false,
        )
        assertTrue(resolved.parakeetV3Active)
        assertFalse(resolved.nemotronOfflineFallbackActive)
        assertEquals("parakeet_v3", resolved.offlineResolution!!.resolvedPackId)
        assertFalse(resolved.offlineResolution!!.isFallback)
    }

    @Test
    fun `explicit missing choice sets fallback flag and descriptive reason`() {
        val resolved = OfflineSttDictationEngine.resolveOfflineWithReason(
            choice = DictationAsrChoice.PARAKEET_V3,
            parakeetV3Ready = false,
            nemotronLiveAsrReady = false,
            tsttReady = true,
            whistleReady = false,
        )
        assertEquals(SpeechInputMode.TSTT_STT, resolved.speechBackend)
        assertTrue(resolved.offlineResolution!!.isFallback)
        assertEquals("PREFERRED_NOT_INSTALLED_FALLBACK_TSTT", resolved.offlineResolution!!.reasonCode)
    }

    @Test
    fun `nemotron chunked word clamping prevents trailing silence overshoot`() {
        val clamped = NemotronOfflineFallback.clampAndShiftWords(
            words = listOf(TimedWord("hello", 100L, 1_500L)),
            startMs = 2_000L,
            endMs = 3_000L,
        )
        assertEquals(2_100L, clamped.first().startMs)
        assertEquals(3_000L, clamped.first().endMs)
    }

    @Test
    fun `sanitizeToken strips filesystem paths and delimiters`() {
        val safe = LocalDiagnostics.sanitizeToken("Failed opening /data/user/0/app/rec.wav, err=IO")
        assertFalse(safe.contains("/data/user"))
        assertFalse(safe.contains(","))
        assertFalse(safe.contains("="))
    }

    @Test
    fun `local diagnostics records dictation kinds to ndjson`() {
        val diag = LocalDiagnostics(LongSupplier { 1234L })
        diag.record(LocalDiagnostics.Kind.DICTATION_MODEL, 0L, "resolved=nemotron_live_asr,fallback=true")
        diag.record(LocalDiagnostics.Kind.DICTATION_DIARIZE, 450L, "outcome=NO_SPEAKERS_DETECTED")
        diag.record(LocalDiagnostics.Kind.DICTATION_TRANSCRIBE, 2100L, "outcome=SUCCESS,turns=4")

        val ndjson = diag.toNdjson()
        assertTrue(ndjson.contains("\"kind\":\"DICTATION_MODEL\""))
        assertTrue(ndjson.contains("\"kind\":\"DICTATION_DIARIZE\""))
        assertTrue(ndjson.contains("\"kind\":\"DICTATION_TRANSCRIBE\""))
        assertEquals(3, diag.snapshot().size)
    }
}
