package com.notcherry.lfm3pocket.dictation

import com.notcherry.lfm3pocket.EnrolledSpeakerEntity
import com.notcherry.lfm3pocket.MeetingSessionEntity
import com.notcherry.lfm3pocket.MeetingTranscriptDao
import com.notcherry.lfm3pocket.MeetingTranscriptDatabase
import com.notcherry.lfm3pocket.MeetingTranscriptRepository
import com.notcherry.lfm3pocket.SessionSpeakerEntity
import com.notcherry.lfm3pocket.TranscriptTurnEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DictationWavAndRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun wavHeaderHasValidRiffWaveFormatAndDataSizes() {
        val pcmBytes = 32_000L // 1 second @ 16 kHz mono PCM16
        val header = DictationAudioRecorder.buildWavHeader(pcmBytes)
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(header, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(header, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(header, 36, 4, Charsets.US_ASCII))

        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + pcmBytes.toInt(), bb.getInt(4))
        assertEquals(16, bb.getInt(16))
        assertEquals(1.toShort(), bb.getShort(20)) // PCM
        assertEquals(1.toShort(), bb.getShort(22)) // mono
        assertEquals(16_000, bb.getInt(24))
        assertEquals(32_000, bb.getInt(28)) // byteRate
        assertEquals(16.toShort(), bb.getShort(34)) // bitsPerSample
        assertEquals(pcmBytes.toInt(), bb.getInt(40))
    }

    @Test
    fun detectSpeechWindowsFindsTwoBurstsSeparatedBySilence() {
        val wav = tmp.newFile("synthetic.wav")
        // 0.5s loud, 1.0s silence, 0.5s loud = 2.0s total (32,000 samples)
        val totalSamples = 32_000
        val pcm = ByteArray(totalSamples * 2)
        fun writeSample(idx: Int, value: Short) {
            pcm[idx * 2] = (value.toInt() and 0xFF).toByte()
            pcm[idx * 2 + 1] = ((value.toInt() shr 8) and 0xFF).toByte()
        }
        for (i in 0 until 8_000) writeSample(i, 4000)
        for (i in 24_000 until 32_000) writeSample(i, -4000)

        FileOutputStream(wav).use { out ->
            out.write(DictationAudioRecorder.buildWavHeader(pcm.size.toLong()))
            out.write(pcm)
        }

        val windows = WavWaveformAndSegmentEngine.detectSpeechWindows(wav)
        assertEquals(2, windows.size)
        assertTrue(windows[0].second - windows[0].first >= 400L)
        assertTrue(windows[1].first >= 1_400L)
    }

    @Test
    fun repositoryRefusesFakeVoiceprintClearsSelfOverlapAndDeletesFiles() {
        val dao = InMemoryMeetingDao()
        val repo = MeetingTranscriptRepository(dao)

        val wav = tmp.newFile("session_audio.wav")
        wav.writeBytes(DictationAudioRecorder.buildWavHeader(0L))
        val exportsDir = tmp.newFolder("exports")

        val sessionId = repo.saveSession(
            title = "Spotkanie zespołu",
            durationMs = 5_000L,
            wavPath = wav.absolutePath,
            turns = listOf(
                AlignedTurn("speaker_1", 0L, 2_000L, "Hello", overlapSpeakerId = "speaker_2"),
                AlignedTurn("speaker_2", 2_500L, 4_000L, "Hi", overlapSpeakerId = "speaker_1"),
            ),
            speakerNames = mapOf("speaker_1" to "Anna", "speaker_2" to "Marek"),
            defaultSpeakerFormatter = { "Speaker $it" },
        )

        // Enrollment without centroid must be rejected (no fake [0.5, 0.5, 0.5, 0.5])
        val spkNoCentroid = dao.getSpeakers(sessionId).first { it.speakerId == "speaker_1" }
        assertFalse(repo.enrollSpeaker(sessionId, spkNoCentroid))
        assertTrue(dao.listEnrolledSpeakers().isEmpty())

        // Enrollment with real centroid succeeds atomically
        val realBlob = MeetingTranscriptDatabase.floatArrayToBytes(floatArrayOf(0.8f, 0.6f))
        assertTrue(repo.enrollSpeaker(sessionId, spkNoCentroid.copy(centroidBlob = realBlob)))
        assertEquals(1, dao.listEnrolledSpeakers().size)

        // Merging speaker_2 into speaker_1 must clear self-overlap on speaker_1
        repo.mergeSpeakers(sessionId, "speaker_2", "speaker_1")
        val turnsAfterMerge = dao.getTurns(sessionId)
        assertEquals(2, turnsAfterMerge.size)
        turnsAfterMerge.forEach { t ->
            assertEquals("speaker_1", t.speakerId)
            assertNull(t.overlapSpeakerId)
        }

        // Create matching export file and verify deleteSession removes WAV + export
        val exportStem = DictationFileHandoff.sanitizeFileStem("Spotkanie zespołu", sessionId)
        val srtFile = File(exportsDir, "$exportStem.srt").apply { writeText("1\n") }
        assertTrue(wav.exists())
        assertTrue(srtFile.exists())

        repo.deleteSession(sessionId, exportsDir)
        assertNull(dao.getSession(sessionId))
        assertFalse(wav.exists())
        assertFalse(srtFile.exists())
    }

    @Test
    fun splitLongWindowsChunksMonologuesAndSkipsEmptyRanges() {
        val chunks = WavWaveformAndSegmentEngine.splitLongWindows(
            windows = listOf(0L to 65_000L, 70_000L to 70_000L, 80_000L to 90_000L),
            maxWindowMs = 28_000L,
        )
        assertEquals(
            listOf(
                0L to 28_000L,
                28_000L to 56_000L,
                56_000L to 65_000L,
                80_000L to 90_000L,
            ),
            chunks,
        )
    }

    @Test
    fun readPcm16RangeAsFloatDecodesRequestedWindowAccurately() {
        val wav = tmp.newFile("slice.wav")
        // 1.0s @ 16 kHz: first 0.5s = +16384 (~+0.5f), second 0.5s = -16384 (~-0.5f)
        val totalSamples = 16_000
        val pcm = ByteArray(totalSamples * 2)
        fun writeSample(idx: Int, value: Short) {
            pcm[idx * 2] = (value.toInt() and 0xFF).toByte()
            pcm[idx * 2 + 1] = ((value.toInt() shr 8) and 0xFF).toByte()
        }
        for (i in 0 until 8_000) writeSample(i, 16_384)
        for (i in 8_000 until 16_000) writeSample(i, -16_384)
        FileOutputStream(wav).use { out ->
            out.write(DictationAudioRecorder.buildWavHeader(pcm.size.toLong()))
            out.write(pcm)
        }

        val firstHalf = WavWaveformAndSegmentEngine.readPcm16RangeAsFloat(wav, 100L, 400L)
        assertEquals(4_800, firstHalf.size)
        assertEquals(0.5f, firstHalf[0], 0.001f)
        assertEquals(0.5f, firstHalf.last(), 0.001f)

        val secondHalf = WavWaveformAndSegmentEngine.readPcm16RangeAsFloat(wav, 600L, 1_500L)
        assertEquals(6_400, secondHalf.size) // clamped to 1,000 ms
        assertEquals(-0.5f, secondHalf[0], 0.001f)
        assertEquals(-0.5f, secondHalf.last(), 0.001f)
    }

    @Test
    fun updateSessionTranscriptUpgradesAudioOnlySessionAndPreservesSpeakerNames() {
        val dao = InMemoryMeetingDao()
        val repo = MeetingTranscriptRepository(dao)
        val wav = tmp.newFile("upgrade.wav")
        wav.writeBytes(DictationAudioRecorder.buildWavHeader(0L))

        val sessionId = repo.saveSession(
            title = "Standup",
            durationMs = 4_000L,
            wavPath = wav.absolutePath,
            turns = listOf(AlignedTurn("speaker_1", 0L, 3_000L, "Audio segment 1", isProvisional = true)),
            speakerNames = mapOf("speaker_1" to "Speaker 1"),
            defaultSpeakerFormatter = { "Speaker $it" },
            languageHint = "audio",
            status = "RECORDED",
        )
        repo.renameSpeaker(sessionId, "speaker_1", "Alicja")

        val updated = repo.updateSessionTranscript(
            sessionId = sessionId,
            turns = listOf(AlignedTurn("speaker_1", 0L, 3_000L, "Ship the release today.", isProvisional = false)),
            speakerNames = mapOf("speaker_1" to "Speaker 1"),
            defaultSpeakerFormatter = { "Speaker $it" },
            languageHint = "en",
            status = "TRANSCRIBED",
        )
        assertTrue(updated)

        val bundle = repo.loadBundle(sessionId)!!
        assertFalse(bundle.isAudioOnly)
        assertEquals("en", bundle.session.languageHint)
        assertEquals("TRANSCRIBED", bundle.session.status)
        assertEquals("Ship the release today.", bundle.turns.single().text)
        assertEquals("Alicja", bundle.speakerNameMap()["speaker_1"])
    }

    @Test
    fun alignSpeakerForWindowAndRetranscribePreserveMultiSpeakerMetadata() {
        val existingTurns = listOf(
            AlignedTurn("speaker_1", 0L, 2_000L, "First"),
            AlignedTurn("speaker_2", 2_200L, 5_000L, "Second"),
        )
        assertEquals("speaker_1", OfflineSttDictationEngine.alignSpeakerForWindow(200L, 1_800L, existingTurns))
        assertEquals("speaker_2", OfflineSttDictationEngine.alignSpeakerForWindow(2_500L, 4_800L, existingTurns))
        assertEquals("speaker_1", OfflineSttDictationEngine.alignSpeakerForWindow(6_000L, 7_000L, existingTurns))

        val dao = InMemoryMeetingDao()
        val repo = MeetingTranscriptRepository(dao)
        val wav = tmp.newFile("multi.wav")
        wav.writeBytes(DictationAudioRecorder.buildWavHeader(0L))

        val sessionId = repo.saveSession(
            title = "Duo",
            durationMs = 6_000L,
            wavPath = wav.absolutePath,
            turns = existingTurns,
            speakerNames = mapOf("speaker_1" to "Anna", "speaker_2" to "Marek"),
            defaultSpeakerFormatter = { "Speaker $it" },
            centroids = mapOf("speaker_2" to floatArrayOf(0.5f, 0.5f)),
            languageHint = "en",
            status = "TRANSCRIBED",
        )

        // Re-transcribe even if only speaker_1 appears in new turns: speaker_2 metadata must remain intact
        val updated = repo.updateSessionTranscript(
            sessionId = sessionId,
            turns = listOf(AlignedTurn("speaker_1", 0L, 2_000L, "Updated first", isProvisional = false)),
            speakerNames = mapOf("speaker_1" to "Speaker 1"),
            defaultSpeakerFormatter = { "Speaker $it" },
            languageHint = "en",
            status = "TRANSCRIBED",
        )
        assertTrue(updated)
        val bundle = repo.loadBundle(sessionId)!!
        assertEquals("Anna", bundle.speakerNameMap()["speaker_1"])
        assertEquals("Marek", bundle.speakerNameMap()["speaker_2"])
        assertTrue(bundle.speakers.first { it.speakerId == "speaker_2" }.centroidBlob != null)
    }

    @Test
    fun updateSessionTranscriptReplaceSpeakersPersistsCentroidsAndCarriesOverRenamedSpeaker() {
        val dao = InMemoryMeetingDao()
        val repo = MeetingTranscriptRepository(dao)
        val wavFile = tmp.newFile("diar_replace.wav")
        val embA = FloatArray(192) { i -> if (i < 96) 1f else 0f }
        val embB = FloatArray(192) { i -> if (i >= 96) 1f else 0f }

        val sessionId = repo.saveSession(
            title = "Polish Meeting",
            durationMs = 10_000L,
            wavPath = wavFile.absolutePath,
            turns = listOf(AlignedTurn("speaker_1", 0L, 10_000L, "Segment 1", isProvisional = true)),
            speakerNames = mapOf("speaker_1" to "Speaker 1"),
            defaultSpeakerFormatter = { "Speaker $it" },
            languageHint = "audio",
        )

        // First neural diarization pass produces 2 speakers with real 192-dim centroids
        assertTrue(
            repo.updateSessionTranscript(
                sessionId = sessionId,
                turns = listOf(
                    AlignedTurn("speaker_1", 0L, 4_000L, "Cześć!"),
                    AlignedTurn("speaker_2", 4_100L, 8_000L, "Hej!"),
                ),
                speakerNames = mapOf("speaker_1" to "Speaker 1", "speaker_2" to "Speaker 2"),
                defaultSpeakerFormatter = { "Speaker $it" },
                centroids = mapOf("speaker_1" to embA, "speaker_2" to embB),
                languageHint = "multi",
                replaceSpeakers = true,
            ),
        )
        val afterFirst = repo.loadBundle(sessionId)!!
        assertEquals(2, afterFirst.speakers.size)
        // Voiceprint enrollment now succeeds because real centroidBlob was persisted
        assertTrue(repo.enrollSpeaker(sessionId, afterFirst.speakers.first { it.speakerId == "speaker_1" }))

        // User renames speaker_2 to "Anna", then re-transcribes with fresh diarization
        repo.renameSpeaker(sessionId, "speaker_2", "Anna")
        assertTrue(
            repo.updateSessionTranscript(
                sessionId = sessionId,
                turns = listOf(
                    AlignedTurn("speaker_1", 0L, 4_000L, "Cześć ponownie!"),
                    AlignedTurn("speaker_2", 4_100L, 8_000L, "Hej!"),
                ),
                speakerNames = mapOf("speaker_1" to "Speaker 1", "speaker_2" to "Speaker 2"),
                defaultSpeakerFormatter = { "Speaker $it" },
                centroids = mapOf("speaker_1" to embA, "speaker_2" to embB),
                languageHint = "multi",
                enrolledProfileIds = mapOf("speaker_1" to "prof_1"),
                replaceSpeakers = true,
            ),
        )
        val afterSecond = repo.loadBundle(sessionId)!!
        assertEquals("Anna", afterSecond.speakerNameMap()["speaker_2"])
        assertEquals("prof_1", afterSecond.speakers.first { it.speakerId == "speaker_1" }.enrolledProfileId)
    }

    @Test
    fun updateSessionTranscriptLegacyNullCentroidPreservesCustomNamesOneToOneWithoutDefaultLeak() {
        val dao = InMemoryMeetingDao()
        val repo = MeetingTranscriptRepository(dao)
        val wavFile = tmp.newFile("legacy_null_centroid.wav")
        val embA = FloatArray(192) { i -> if (i < 96) 1f else 0f }
        val embB = FloatArray(192) { i -> if (i >= 96) 1f else 0f }

        // Legacy session with centroidBlob == null: user renamed speaker_1 -> "Dawid", kept speaker_2 default "Speaker 2"
        val sessionId = repo.saveSession(
            title = "Legacy Session",
            durationMs = 10_000L,
            wavPath = wavFile.absolutePath,
            turns = listOf(
                AlignedTurn("speaker_1", 0L, 4_000L, "Cześć"),
                AlignedTurn("speaker_2", 4_200L, 9_000L, "Hej"),
            ),
            speakerNames = mapOf("speaker_1" to "Dawid", "speaker_2" to "Speaker 2"),
            defaultSpeakerFormatter = { "Speaker $it" },
            centroids = emptyMap(), // centroidBlob == null!
            languageHint = "multi",
        )

        // Fresh neural diarization flips IDs (new speaker_1 is on 4.2..9s, new speaker_2 is on 0..4s)
        assertTrue(
            repo.updateSessionTranscript(
                sessionId = sessionId,
                turns = listOf(
                    AlignedTurn("speaker_1", 4_200L, 9_000L, "Hej!"),
                    AlignedTurn("speaker_2", 0L, 4_000L, "Cześć!"),
                ),
                speakerNames = mapOf("speaker_1" to "Speaker 1", "speaker_2" to "Speaker 2"),
                defaultSpeakerFormatter = { "Speaker $it" },
                centroids = mapOf("speaker_1" to embB, "speaker_2" to embA),
                languageHint = "multi",
                replaceSpeakers = true,
            ),
        )
        val updated = repo.loadBundle(sessionId)!!
        // Custom name "Dawid" follows temporal overlap onto new speaker_2 strictly 1:1
        assertEquals("Dawid", updated.speakerNameMap()["speaker_2"])
        // Default name "Speaker 2" was NOT leaked onto new speaker_1
        assertEquals("Speaker 1", updated.speakerNameMap()["speaker_1"])
    }

    private class InMemoryMeetingDao : MeetingTranscriptDao {
        private val sessions = LinkedHashMap<String, MeetingSessionEntity>()
        private val turns = ArrayList<TranscriptTurnEntity>()
        private val speakers = ArrayList<SessionSpeakerEntity>()
        private val enrolled = LinkedHashMap<String, EnrolledSpeakerEntity>()

        override fun listSessions() = sessions.values.sortedByDescending { it.createdAt }
        override fun getSession(id: String) = sessions[id]
        override fun upsertSession(session: MeetingSessionEntity) { sessions[session.id] = session }
        override fun deleteSession(id: String): Int {
            turns.removeAll { it.sessionId == id }
            speakers.removeAll { it.sessionId == id }
            return if (sessions.remove(id) != null) 1 else 0
        }
        override fun getTurns(sessionId: String) = turns.filter { it.sessionId == sessionId }.sortedBy { it.sequence }
        override fun insertTurns(turns: List<TranscriptTurnEntity>) { this.turns.addAll(turns) }
        override fun deleteTurns(sessionId: String) { turns.removeAll { it.sessionId == sessionId } }
        override fun reassignTurnSpeaker(sessionId: String, sourceSpeakerId: String, targetSpeakerId: String) {
            for (i in turns.indices) {
                val t = turns[i]
                if (t.sessionId == sessionId && t.speakerId == sourceSpeakerId) {
                    turns[i] = t.copy(speakerId = targetSpeakerId)
                }
            }
        }
        override fun clearOverlapSpeaker(sessionId: String, sourceSpeakerId: String) {
            for (i in turns.indices) {
                val t = turns[i]
                if (t.sessionId == sessionId && t.overlapSpeakerId == sourceSpeakerId) {
                    turns[i] = t.copy(overlapSpeakerId = null)
                }
            }
        }
        override fun clearSelfOverlaps(sessionId: String) {
            for (i in turns.indices) {
                val t = turns[i]
                if (t.sessionId == sessionId && t.overlapSpeakerId == t.speakerId) {
                    turns[i] = t.copy(overlapSpeakerId = null)
                }
            }
        }
        override fun getSpeakers(sessionId: String) = speakers.filter { it.sessionId == sessionId }.sortedBy { it.speakerId }
        override fun upsertSpeakers(speakers: List<SessionSpeakerEntity>) {
            for (sp in speakers) {
                this.speakers.removeAll { it.sessionId == sp.sessionId && it.speakerId == sp.speakerId }
                this.speakers.add(sp)
            }
        }
        override fun renameSpeaker(sessionId: String, speakerId: String, newName: String) {
            for (i in speakers.indices) {
                val s = speakers[i]
                if (s.sessionId == sessionId && s.speakerId == speakerId) {
                    speakers[i] = s.copy(displayName = newName)
                }
            }
        }
        override fun linkSpeakerProfile(sessionId: String, speakerId: String, profileId: String?) {
            for (i in speakers.indices) {
                val s = speakers[i]
                if (s.sessionId == sessionId && s.speakerId == speakerId) {
                    speakers[i] = s.copy(enrolledProfileId = profileId)
                }
            }
        }
        override fun deleteSpeaker(sessionId: String, speakerId: String) {
            speakers.removeAll { it.sessionId == sessionId && it.speakerId == speakerId }
        }
        override fun deleteSpeakers(sessionId: String) {
            speakers.removeAll { it.sessionId == sessionId }
        }
        override fun listEnrolledSpeakers() = enrolled.values.sortedBy { it.displayName }
        override fun upsertEnrolledSpeaker(profile: EnrolledSpeakerEntity) { enrolled[profile.id] = profile }
        override fun deleteEnrolledSpeaker(id: String) { enrolled.remove(id) }
    }
}
