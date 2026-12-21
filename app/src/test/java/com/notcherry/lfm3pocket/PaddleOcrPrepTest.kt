package com.notcherry.lfm3pocket

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Prep-slice contract: manifest unpinned, stub unavailable, settings honest,
 * ledger kind `ocr_quality`. Synthetic pins below are test fixtures only and
 * must never be copied into the real manifest.
 */
class PaddleOcrPrepTest {
    private class FakeDao : SceneLedgerDao {
        val rows = ArrayList<SceneObservation>()
        override fun insertObservation(value: SceneObservation) { rows.add(value) }
        override fun observations(id: String): List<SceneObservation> =
            rows.filter { it.conversationId == id }.sortedBy { it.seq }
        override fun recentLive(id: String, now: Long, limit: Int): List<SceneObservation> =
            rows.filter { it.conversationId == id && (it.pinned || it.expiresAt > now) }
                .sortedByDescending { it.seq }.take(limit)
        override fun lastSeq(id: String): Long? =
            rows.filter { it.conversationId == id }.maxOfOrNull { it.seq }
        override fun pruneExpired(id: String, now: Long): Int {
            val before = rows.size
            rows.removeAll { it.conversationId == id && !it.pinned && it.expiresAt <= now }
            return before - rows.size
        }
        override fun setPinned(id: String, pinned: Boolean, expiresAt: Long): Int = 0
        override fun deleteSession(
            conversationId: String, sessionId: String, includePinned: Boolean,
        ): Int = 0
        override fun deleteConversation(conversationId: String, includePinned: Boolean): Int = 0
        override fun deleteObservation(id: String): Int = 0
    }

    private fun line(text: String, top: Int, confidence: Double = 0.9): PaddleOcrLine =
        PaddleOcrLine.fromBox(
            id = 1,
            text = text,
            box = MirageBox(50, top, 450, top + 40),
            confidence = confidence,
        )

    @Test
    fun realManifestIsUnpinnedWithNoInventedHashes() {
        assertFalse(PaddleOcrModelManifest.isPinned)
        assertTrue(PaddleOcrModelManifest.pinProblems(PaddleOcrModelManifest.FILES).isNotEmpty())
        for (file in PaddleOcrModelManifest.FILES) {
            assertNull(file.fileName)
            assertNull(file.sourceUrl)
            assertNull(file.sha256)
            assertNull(file.expectedBytes)
            assertFalse(file.isPinned)
        }
        assertEquals(
            PaddleOcrModelManifest.REQUIRED_ROLES,
            PaddleOcrModelManifest.FILES.map { it.role }.toSet(),
        )
    }

    @Test
    fun syntheticCompletePinPassesAndOversizeFails() {
        fun slot(id: String, role: PaddleOcrPackRole, bytes: Long) = PaddleOcrPackFile(
            slotId = id,
            role = role,
            fileName = "$id.bin",
            sourceUrl = "https://example.invalid/$id.bin",
            sha256 = "a".repeat(64),
            expectedBytes = bytes,
        )
        val pinned = listOf(
            slot("det", PaddleOcrPackRole.DETECTION, 4_000_000L),
            slot("rec", PaddleOcrPackRole.RECOGNITION_LATIN, 7_000_000L),
            slot("dict", PaddleOcrPackRole.DICTIONARY, 100_000L),
        )
        assertTrue(PaddleOcrModelManifest.pinProblems(pinned).isEmpty())
        val oversize = pinned.map { it.copy(expectedBytes = 10_000_000L) }
        assertTrue(
            PaddleOcrModelManifest.pinProblems(oversize)
                .any { it.contains("exceeds target") },
        )
        val missingDict = pinned.dropLast(1)
        assertTrue(
            PaddleOcrModelManifest.pinProblems(missingDict)
                .any { it.contains("DICTIONARY") },
        )
        val badHash = pinned.map { it.copy(sha256 = "not-a-hash") }
        assertTrue(PaddleOcrModelManifest.pinProblems(badHash).isNotEmpty())
    }

    @Test
    fun settingsReportPinRequiredUntilPinned() {
        val prep = PaddleOcrSettingsState.compute(
            downloading = false,
            packReady = false,
            runtimeAvailable = false,
        )
        assertEquals(PaddleOcrStatusKind.PIN_REQUIRED, prep.status)
        assertFalse(prep.downloadEnabled)
        assertFalse(prep.removeEnabled)

        val strayPack = PaddleOcrSettingsState.compute(
            downloading = false,
            packReady = true,
            runtimeAvailable = false,
            pinned = false,
        )
        assertEquals(PaddleOcrStatusKind.PIN_REQUIRED, strayPack.status)
        assertTrue(strayPack.removeEnabled)

        val stubRuntime = PaddleOcrSettingsState.compute(
            downloading = false,
            packReady = false,
            runtimeAvailable = false,
            pinned = true,
        )
        assertEquals(PaddleOcrStatusKind.UNAVAILABLE, stubRuntime.status)
        assertTrue(stubRuntime.downloadEnabled)

        val ready = PaddleOcrSettingsState.compute(
            downloading = false,
            packReady = true,
            runtimeAvailable = true,
            pinned = true,
        )
        assertEquals(PaddleOcrStatusKind.READY, ready.status)
        assertFalse(ready.downloadEnabled)
        assertTrue(ready.removeEnabled)
    }

    @Test
    fun stubBridgeIsUnavailableWithPinRequiredReason() {
        val availability = StubPaddleOcrBridge.availability(null)
        assertFalse(availability.available)
        assertEquals(PaddleOcrUnavailableReason.PIN_REQUIRED, availability.reason)

        val result = StubPaddleOcrBridge.recognize(
            PaddleOcrRequest(imageWidth = 2, imageHeight = 2),
            ByteBuffer.allocate(2 * 2 * 3),
        )
        val unavailable = result as PaddleOcrResult.Unavailable
        assertEquals(PaddleOcrUnavailableReason.PIN_REQUIRED, unavailable.reason)

        val invalid = StubPaddleOcrBridge.recognize(
            PaddleOcrRequest(imageWidth = 2, imageHeight = 2),
            ByteBuffer.allocate(3),
        )
        assertTrue(invalid is PaddleOcrResult.Error)

        val badRoi = PaddleOcrRequest(
            imageWidth = 2,
            imageHeight = 2,
            roi = MirageBox(900, 0, 100, 100),
        )
        assertTrue(badRoi.problem(12) != null)
    }

    @Test
    fun ledgerKindIsOcrQualityAndMirageKindsUnchanged() {
        assertEquals("ocr_quality", SceneLedger.OCR_QUALITY_KIND)
        assertTrue(SceneLedger.OCR_QUALITY_KIND in SceneLedger.KINDS)
        assertTrue("SCENE" in SceneLedger.KINDS)
        assertTrue("DOCUMENT" in SceneLedger.KINDS)
        assertTrue("TEXT" in SceneLedger.KINDS)
    }

    @Test
    fun ledgerAppendStoresReadingOrderPinAndConfidence() {
        val dao = FakeDao()
        val repo = PaddleOcrLedgerRepository(dao)
        val result = repo.append(
            conversationId = "c1",
            sessionId = "s1",
            lines = listOf(line("druga linia", 160, 0.80), line("pierwsza linia", 100, 1.0)),
            engine = PaddleOcrModelManifest.ENGINE,
            modelPin = PaddleOcrModelManifest.pinLabel,
            languageTag = "pl",
            contentKind = PaddleOcrContentKind.DOCUMENT,
            frameHash = 4242L,
            nowMs = 1_000L,
        )
        val inserted = result as OcrLedgerAppendResult.Inserted
        assertEquals("ocr_quality", inserted.observation.kind)
        assertEquals(0.9, inserted.observation.confidence, 0.0001)
        assertNull(inserted.observation.frameRef)
        assertFalse(inserted.observation.pinned)
        assertTrue(inserted.observation.extractedTextJson.contains("\"engine\""))
        assertTrue(inserted.observation.extractedTextJson.contains("\"modelPin\""))
        // Prompt slice renders the object shape like the Mirage array shape.
        assertEquals(
            listOf("pierwsza linia", "druga linia"),
            ScenePromptSlice.extractedLines(inserted.observation),
        )
    }

    @Test
    fun ledgerRefusesSensitiveAndEmptyContent() {
        val dao = FakeDao()
        val repo = PaddleOcrLedgerRepository(dao)
        val sensitive = repo.append(
            "c1", "s1", listOf(line("dowód osobisty", 100)),
            "PaddleOCR", "unpinned", "pl",
            PaddleOcrContentKind.SENSITIVE_ID, 1L, 0L,
        )
        assertTrue(sensitive is OcrLedgerAppendResult.Refused)
        val empty = repo.append(
            "c1", "s1", emptyList(),
            "PaddleOCR", "unpinned", "pl",
            PaddleOcrContentKind.DOCUMENT, 1L, 0L,
        )
        assertTrue(empty is OcrLedgerAppendResult.Refused)
        assertTrue(dao.rows.isEmpty())
    }

    @Test
    fun ledgerDedupesAgainstOcrOnlyNotAgainstMirage() {
        val dao = FakeDao()
        dao.rows.add(
            SceneObservation(
                "c1/OBS-1", "c1", "s1", 1L, 0L, "TEXT", "mleko chleb",
                "[{\"text\":\"mleko chleb\"}]", 0.7, 777L, null, false, 60_000L,
            ),
        )
        val repo = PaddleOcrLedgerRepository(dao)
        val first = repo.append(
            "c1", "s1", listOf(line("mleko chleb", 100)),
            "PaddleOCR", "unpinned", "pl",
            PaddleOcrContentKind.RECEIPT_OR_TABLE, 777L, 1_000L,
        )
        assertTrue(first is OcrLedgerAppendResult.Inserted)
        val second = repo.append(
            "c1", "s1", listOf(line("mleko chleb", 100)),
            "PaddleOCR", "unpinned", "pl",
            PaddleOcrContentKind.RECEIPT_OR_TABLE, 777L, 2_000L,
        )
        assertTrue(second is OcrLedgerAppendResult.Duplicate)
        assertEquals(2, dao.rows.size)
    }
}
