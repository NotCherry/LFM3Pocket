package com.notcherry.lfm3pocket

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import com.notcherry.lfm3pocket.dictation.AlignedTurn
import com.notcherry.lfm3pocket.dictation.DictationFileHandoff
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

@Entity(tableName = "meeting_sessions")
data class MeetingSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAt: Long,
    val durationMs: Long,
    val wavPath: String,
    val languageHint: String = "audio",
    val status: String = "RECORDED",
)

@Entity(
    tableName = "transcript_turns",
    foreignKeys = [
        ForeignKey(
            entity = MeetingSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["sessionId", "sequence"], unique = true)],
)
data class TranscriptTurnEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val sequence: Int,
    val speakerId: String,
    val overlapSpeakerId: String?,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val isProvisional: Boolean = false,
)

@Entity(
    tableName = "session_speakers",
    primaryKeys = ["sessionId", "speakerId"],
    foreignKeys = [
        ForeignKey(
            entity = MeetingSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class SessionSpeakerEntity(
    val sessionId: String,
    val speakerId: String,
    val displayName: String,
    val enrolledProfileId: String? = null,
    val centroidBlob: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SessionSpeakerEntity) return false
        return sessionId == other.sessionId &&
            speakerId == other.speakerId &&
            displayName == other.displayName &&
            enrolledProfileId == other.enrolledProfileId &&
            (centroidBlob?.contentEquals(other.centroidBlob ?: byteArrayOf()) ?: (other.centroidBlob == null))
    }

    override fun hashCode(): Int {
        var result = sessionId.hashCode()
        result = 31 * result + speakerId.hashCode()
        result = 31 * result + displayName.hashCode()
        result = 31 * result + (enrolledProfileId?.hashCode() ?: 0)
        result = 31 * result + (centroidBlob?.contentHashCode() ?: 0)
        return result
    }
}

@Entity(tableName = "enrolled_speakers")
data class EnrolledSpeakerEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val embeddingBlob: ByteArray,
    val sampleCount: Int = 1,
    val updatedAt: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EnrolledSpeakerEntity) return false
        return id == other.id &&
            displayName == other.displayName &&
            sampleCount == other.sampleCount &&
            updatedAt == other.updatedAt &&
            embeddingBlob.contentEquals(other.embeddingBlob)
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + displayName.hashCode()
        result = 31 * result + embeddingBlob.contentHashCode()
        result = 31 * result + sampleCount
        result = 31 * result + updatedAt.hashCode()
        return result
    }
}

@Dao
interface MeetingTranscriptDao {
    @Query("SELECT * FROM meeting_sessions ORDER BY createdAt DESC")
    fun listSessions(): List<MeetingSessionEntity>

    @Query("SELECT * FROM meeting_sessions WHERE id = :id LIMIT 1")
    fun getSession(id: String): MeetingSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSession(session: MeetingSessionEntity)

    @Query("DELETE FROM meeting_sessions WHERE id = :id")
    fun deleteSession(id: String): Int

    @Query("SELECT * FROM transcript_turns WHERE sessionId = :sessionId ORDER BY sequence ASC")
    fun getTurns(sessionId: String): List<TranscriptTurnEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertTurns(turns: List<TranscriptTurnEntity>)

    @Query("DELETE FROM transcript_turns WHERE sessionId = :sessionId")
    fun deleteTurns(sessionId: String)

    @Query("UPDATE transcript_turns SET speakerId = :targetSpeakerId WHERE sessionId = :sessionId AND speakerId = :sourceSpeakerId")
    fun reassignTurnSpeaker(sessionId: String, sourceSpeakerId: String, targetSpeakerId: String)

    @Query("UPDATE transcript_turns SET overlapSpeakerId = NULL WHERE sessionId = :sessionId AND overlapSpeakerId = :sourceSpeakerId")
    fun clearOverlapSpeaker(sessionId: String, sourceSpeakerId: String)

    @Query("UPDATE transcript_turns SET overlapSpeakerId = NULL WHERE sessionId = :sessionId AND overlapSpeakerId = speakerId")
    fun clearSelfOverlaps(sessionId: String)

    @Query("SELECT * FROM session_speakers WHERE sessionId = :sessionId ORDER BY speakerId ASC")
    fun getSpeakers(sessionId: String): List<SessionSpeakerEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSpeakers(speakers: List<SessionSpeakerEntity>)

    @Query("UPDATE session_speakers SET displayName = :newName WHERE sessionId = :sessionId AND speakerId = :speakerId")
    fun renameSpeaker(sessionId: String, speakerId: String, newName: String)

    @Query("UPDATE session_speakers SET enrolledProfileId = :profileId WHERE sessionId = :sessionId AND speakerId = :speakerId")
    fun linkSpeakerProfile(sessionId: String, speakerId: String, profileId: String?)

    @Query("DELETE FROM session_speakers WHERE sessionId = :sessionId AND speakerId = :speakerId")
    fun deleteSpeaker(sessionId: String, speakerId: String)

    @Query("DELETE FROM session_speakers WHERE sessionId = :sessionId")
    fun deleteSpeakers(sessionId: String)

    @Query("SELECT * FROM enrolled_speakers ORDER BY displayName ASC")
    fun listEnrolledSpeakers(): List<EnrolledSpeakerEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertEnrolledSpeaker(profile: EnrolledSpeakerEntity)

    @Query("DELETE FROM enrolled_speakers WHERE id = :id")
    fun deleteEnrolledSpeaker(id: String)

    @Transaction
    fun saveCompleteSession(
        session: MeetingSessionEntity,
        turns: List<TranscriptTurnEntity>,
        speakers: List<SessionSpeakerEntity>,
    ) {
        upsertSession(session)
        deleteTurns(session.id)
        if (turns.isNotEmpty()) insertTurns(turns)
        if (speakers.isNotEmpty()) upsertSpeakers(speakers)
    }

    @Transaction
    fun mergeSpeakers(sessionId: String, sourceSpeakerId: String, targetSpeakerId: String) {
        if (sourceSpeakerId == targetSpeakerId) return
        reassignTurnSpeaker(sessionId, sourceSpeakerId, targetSpeakerId)
        clearOverlapSpeaker(sessionId, sourceSpeakerId)
        clearSelfOverlaps(sessionId)
        deleteSpeaker(sessionId, sourceSpeakerId)
    }

    @Transaction
    fun enrollSpeakerAtomic(
        sessionId: String,
        speakerId: String,
        profile: EnrolledSpeakerEntity,
    ) {
        upsertEnrolledSpeaker(profile)
        linkSpeakerProfile(sessionId, speakerId, profile.id)
    }

    @Transaction
    fun updateSessionTranscriptAtomic(
        sessionId: String,
        turns: List<TranscriptTurnEntity>,
        speakerNames: Map<String, String>,
        centroidBlobs: Map<String, ByteArray>,
        defaultSpeakerFormatter: (index: Int) -> String,
        languageHint: String,
        status: String,
        enrolledProfileIds: Map<String, String> = emptyMap(),
        replaceSpeakers: Boolean = false,
    ): Boolean {
        val existing = getSession(sessionId) ?: return false
        val existingSpeakersList = getSpeakers(sessionId)
        val existingSpeakers = existingSpeakersList.associateBy { it.speakerId }
        val updatedSession = existing.copy(
            languageHint = languageHint,
            status = status,
        )
        val distinctSpeakerIds = LinkedHashSet<String>()
        if (!replaceSpeakers) {
            existingSpeakers.keys.forEach { distinctSpeakerIds.add(it) }
        }
        turns.forEach {
            distinctSpeakerIds.add(it.speakerId)
            if (it.overlapSpeakerId != null) distinctSpeakerIds.add(it.overlapSpeakerId)
        }
        speakerNames.keys.forEach { distinctSpeakerIds.add(it) }

        // Carry over custom user-renamed display names across re-diarization when centroids match.
        val prevNamedByCentroid = if (replaceSpeakers) {
            existingSpeakersList.mapNotNull { prev ->
                val vec = MeetingTranscriptDatabase.bytesToFloatArray(prev.centroidBlob)
                if (vec.isNotEmpty() && prev.displayName.isNotBlank()) prev to vec else null
            }
        } else {
            emptyList()
        }

        val speakerEntities = distinctSpeakerIds.mapIndexed { idx, spkId ->
            val prev = existingSpeakers[spkId]
            val newCentroidBlob = centroidBlobs[spkId]
            val matchedEnrolledId = enrolledProfileIds[spkId]
            val carriedName = if (replaceSpeakers && matchedEnrolledId == null && newCentroidBlob != null) {
                val newVec = MeetingTranscriptDatabase.bytesToFloatArray(newCentroidBlob)
                prevNamedByCentroid
                    .map { (oldSpk, oldVec) ->
                        oldSpk to com.notcherry.lfm3pocket.dictation.SpeakerClusteringEngine.cosineSimilarity(newVec, oldVec)
                    }
                    .filter { it.second >= com.notcherry.lfm3pocket.dictation.SpeakerClusteringEngine.DEFAULT_ENROLLMENT_COSINE_THRESHOLD }
                    .maxByOrNull { it.second }
                    ?.first
                    ?.displayName
            } else {
                null
            }
            val resolvedName = when {
                matchedEnrolledId != null -> speakerNames[spkId]?.takeIf { it.isNotBlank() }
                carriedName != null -> carriedName
                !replaceSpeakers && prev?.displayName?.isNotBlank() == true -> prev.displayName
                else -> speakerNames[spkId]?.takeIf { it.isNotBlank() }
            } ?: defaultSpeakerFormatter(idx + 1)

            SessionSpeakerEntity(
                sessionId = sessionId,
                speakerId = spkId,
                displayName = resolvedName,
                enrolledProfileId = matchedEnrolledId ?: if (!replaceSpeakers) prev?.enrolledProfileId else null,
                centroidBlob = newCentroidBlob ?: if (!replaceSpeakers) prev?.centroidBlob else null,
            )
        }
        if (replaceSpeakers) {
            deleteSpeakers(sessionId)
        }
        saveCompleteSession(updatedSession, turns, speakerEntities)
        return true
    }
}

@Database(
    entities = [
        MeetingSessionEntity::class,
        TranscriptTurnEntity::class,
        SessionSpeakerEntity::class,
        EnrolledSpeakerEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class MeetingTranscriptDatabase : RoomDatabase() {
    abstract fun dao(): MeetingTranscriptDao

    companion object {
        const val NAME = "meeting_transcripts.db"

        @Volatile
        private var instance: MeetingTranscriptDatabase? = null

        @JvmStatic
        fun get(context: Context): MeetingTranscriptDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MeetingTranscriptDatabase::class.java,
                    NAME,
                ).build().also { instance = it }
            }

        fun floatArrayToBytes(values: FloatArray): ByteArray {
            val buf = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (v in values) buf.putFloat(v)
            return buf.array()
        }

        fun bytesToFloatArray(bytes: ByteArray?): FloatArray {
            if (bytes == null || bytes.size < 4) return FloatArray(0)
            val count = bytes.size / 4
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(count) { buf.getFloat() }
        }
    }
}

data class MeetingSessionBundle(
    val session: MeetingSessionEntity,
    val turns: List<TranscriptTurnEntity>,
    val speakers: List<SessionSpeakerEntity>,
) {
    val isAudioOnly: Boolean get() = session.languageHint == "audio"

    fun speakerNameMap(): Map<String, String> =
        speakers.associate { it.speakerId to it.displayName }

    fun alignedTurns(): List<AlignedTurn> = turns.map {
        AlignedTurn(
            speakerId = it.speakerId,
            startMs = it.startMs,
            endMs = it.endMs,
            text = it.text,
            overlapSpeakerId = it.overlapSpeakerId,
            isProvisional = it.isProvisional,
        )
    }
}

class MeetingTranscriptRepository(private val dao: MeetingTranscriptDao) {
    fun listSessions(): List<MeetingSessionEntity> = dao.listSessions()

    fun loadBundle(sessionId: String): MeetingSessionBundle? {
        val session = dao.getSession(sessionId) ?: return null
        return MeetingSessionBundle(
            session = session,
            turns = dao.getTurns(sessionId),
            speakers = dao.getSpeakers(sessionId),
        )
    }

    fun saveSession(
        title: String,
        durationMs: Long,
        wavPath: String,
        turns: List<AlignedTurn>,
        speakerNames: Map<String, String>,
        defaultSpeakerFormatter: (index: Int) -> String,
        centroids: Map<String, FloatArray> = emptyMap(),
        languageHint: String = "audio",
        status: String = "RECORDED",
    ): String {
        val sessionId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val session = MeetingSessionEntity(
            id = sessionId,
            title = title,
            createdAt = now,
            durationMs = durationMs.coerceAtLeast(0L),
            wavPath = wavPath,
            languageHint = languageHint,
            status = status,
        )
        val turnEntities = turns.mapIndexed { idx, t ->
            TranscriptTurnEntity(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                sequence = idx,
                speakerId = t.speakerId,
                overlapSpeakerId = t.overlapSpeakerId,
                startMs = t.startMs,
                endMs = t.endMs,
                text = t.text,
                isProvisional = t.isProvisional,
            )
        }
        val distinctSpeakerIds = LinkedHashSet<String>()
        turns.forEach {
            distinctSpeakerIds.add(it.speakerId)
            if (it.overlapSpeakerId != null) distinctSpeakerIds.add(it.overlapSpeakerId)
        }
        speakerNames.keys.forEach { distinctSpeakerIds.add(it) }
        val speakerEntities = distinctSpeakerIds.mapIndexed { idx, spkId ->
            SessionSpeakerEntity(
                sessionId = sessionId,
                speakerId = spkId,
                displayName = speakerNames[spkId]?.takeIf { it.isNotBlank() }
                    ?: defaultSpeakerFormatter(idx + 1),
                centroidBlob = centroids[spkId]?.let { MeetingTranscriptDatabase.floatArrayToBytes(it) },
            )
        }
        dao.saveCompleteSession(session, turnEntities, speakerEntities)
        return sessionId
    }

    fun updateSessionTranscript(
        sessionId: String,
        turns: List<AlignedTurn>,
        speakerNames: Map<String, String>,
        defaultSpeakerFormatter: (index: Int) -> String,
        centroids: Map<String, FloatArray> = emptyMap(),
        languageHint: String,
        status: String = "TRANSCRIBED",
        enrolledProfileIds: Map<String, String> = emptyMap(),
        replaceSpeakers: Boolean = false,
    ): Boolean {
        val turnEntities = turns.mapIndexed { idx, t ->
            TranscriptTurnEntity(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                sequence = idx,
                speakerId = t.speakerId,
                overlapSpeakerId = t.overlapSpeakerId,
                startMs = t.startMs,
                endMs = t.endMs,
                text = t.text,
                isProvisional = t.isProvisional,
            )
        }
        val centroidBlobs = centroids.mapValues { (_, vec) ->
            MeetingTranscriptDatabase.floatArrayToBytes(vec)
        }
        return dao.updateSessionTranscriptAtomic(
            sessionId = sessionId,
            turns = turnEntities,
            speakerNames = speakerNames,
            centroidBlobs = centroidBlobs,
            defaultSpeakerFormatter = defaultSpeakerFormatter,
            languageHint = languageHint,
            status = status,
            enrolledProfileIds = enrolledProfileIds,
            replaceSpeakers = replaceSpeakers,
        )
    }

    fun renameSpeaker(sessionId: String, speakerId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isNotEmpty()) {
            dao.renameSpeaker(sessionId, speakerId, trimmed)
        }
    }

    fun mergeSpeakers(sessionId: String, sourceSpeakerId: String, targetSpeakerId: String) {
        dao.mergeSpeakers(sessionId, sourceSpeakerId, targetSpeakerId)
    }

    /**
     * Enrolls a local speaker voiceprint atomically. Refuses to fabricate synthetic
     * embeddings when [SessionSpeakerEntity.centroidBlob] is absent or empty.
     */
    fun enrollSpeaker(sessionId: String, speaker: SessionSpeakerEntity): Boolean {
        val blob = speaker.centroidBlob
        if (blob == null || blob.size < 4) return false
        val profileId = speaker.enrolledProfileId ?: UUID.randomUUID().toString()
        val profile = EnrolledSpeakerEntity(
            id = profileId,
            displayName = speaker.displayName,
            embeddingBlob = blob,
            updatedAt = System.currentTimeMillis(),
        )
        dao.enrollSpeakerAtomic(sessionId, speaker.speakerId, profile)
        return true
    }

    /**
     * Deletes the session record from SQLite and removes its recorded WAV file and
     * any exported artifacts belonging to this session from app-private storage.
     */
    fun deleteSession(sessionId: String, exportsDir: File? = null) {
        val session = dao.getSession(sessionId)
        dao.deleteSession(sessionId)
        if (session != null) {
            if (session.wavPath.isNotBlank()) {
                try {
                    File(session.wavPath).delete()
                } catch (_: Throwable) {
                }
            }
            if (exportsDir != null && exportsDir.isDirectory) {
                val stemPrefix = DictationFileHandoff.sanitizeFileStem(session.title, session.id)
                exportsDir.listFiles { f -> f.isFile && f.name.startsWith("$stemPrefix.") }
                    ?.forEach { file ->
                        try {
                            file.delete()
                        } catch (_: Throwable) {
                        }
                    }
            }
        }
    }
}
