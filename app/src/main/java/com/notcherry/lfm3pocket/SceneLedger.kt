package com.notcherry.lfm3pocket

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * One Mirage perception entry in the scene ledger (issue #583 PR2).
 * Append-only, OBS seq ids per conversation, model may cite but never edit.
 * frameRef stays null unless the user pins a frame (PR3); unpinned entries
 * expire by TTL. Extracted text is untrusted pixel content.
 */
@Entity(
    tableName = "scene_observations",
    foreignKeys = [ForeignKey(
        entity = HistoryConversation::class,
        parentColumns = ["id"],
        childColumns = ["conversationId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [
        Index(value = ["conversationId", "seq"], unique = true),
        Index(value = ["conversationId", "expiresAt"]),
    ],
)
data class SceneObservation(
    @androidx.room.PrimaryKey val id: String,
    val conversationId: String,
    val sessionId: String,
    val seq: Long,
    val createdAt: Long,
    val kind: String,
    val summary: String,
    val extractedTextJson: String,
    val confidence: Double,
    val frameHash: Long,
    val frameRef: String?,
    val pinned: Boolean,
    val expiresAt: Long,
) {
    init {
        require(id.isNotBlank() && conversationId.isNotBlank() && sessionId.isNotBlank())
        require(seq >= 1 && createdAt >= 0 && expiresAt >= createdAt)
        require(kind in SceneLedger.KINDS)
        require(confidence in 0.0..1.0)
        require(frameRef == null || pinned) { "frame_ref is pin-only" }
    }

    val obsId: String get() = "OBS-$seq"
}

@Dao
interface SceneLedgerDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertObservation(value: SceneObservation)

    @Query("SELECT * FROM scene_observations WHERE conversationId=:id ORDER BY seq ASC")
    fun observations(id: String): List<SceneObservation>

    @Query(
        "SELECT * FROM scene_observations WHERE conversationId=:id AND " +
            "(pinned=1 OR expiresAt>:now) ORDER BY seq DESC LIMIT :limit",
    )
    fun recentLive(id: String, now: Long, limit: Int): List<SceneObservation>

    @Query("SELECT MAX(seq) FROM scene_observations WHERE conversationId=:id")
    fun lastSeq(id: String): Long?

    @Query(
        "DELETE FROM scene_observations WHERE conversationId=:id AND pinned=0 AND expiresAt<=:now",
    )
    fun pruneExpired(id: String, now: Long): Int

    @Query("UPDATE scene_observations SET pinned=:pinned, expiresAt=:expiresAt WHERE id=:id")
    fun setPinned(id: String, pinned: Boolean, expiresAt: Long): Int

    // Discard/forget (issue #583 PR5). Queries only, no schema change.
    // Pinned rows survive unless includePinned is explicitly true; see
    // SceneSessionForget for the pure preview of the same scopes.
    @Query(
        "DELETE FROM scene_observations WHERE conversationId=:conversationId " +
            "AND sessionId=:sessionId AND (pinned=0 OR :includePinned=1)",
    )
    fun deleteSession(conversationId: String, sessionId: String, includePinned: Boolean): Int

    @Query(
        "DELETE FROM scene_observations WHERE conversationId=:conversationId " +
            "AND (pinned=0 OR :includePinned=1)",
    )
    fun deleteConversation(conversationId: String, includePinned: Boolean): Int

    @Query("DELETE FROM scene_observations WHERE id=:id")
    fun deleteObservation(id: String): Int
}

/** Pure scene-ledger rules: summary budget, kind, dedupe, TTL, token estimate. */
object SceneLedger {
    /**
     * Quality-OCR entries (PaddleOCR prep, spec section 4.5). The exact
     * lowercase string is the spec's kind name; the Mirage kinds above are
     * uppercase and already stored in rows and prompts, so they are not
     * renamed to match. [kindFor] never returns this kind: only the
     * quality-OCR append path writes it.
     */
    const val OCR_QUALITY_KIND: String = "ocr_quality"

    val KINDS: Set<String> = setOf("SCENE", "DOCUMENT", "TEXT", OCR_QUALITY_KIND)
    const val MAX_SUMMARY_TOKENS = 40
    const val DEFAULT_TTL_MS: Long = 30L * 60L * 1_000L
    const val DEDUPE_HASH_HAMMING = 4
    const val DEDUPE_TEXT_SIMILARITY = 0.8

    fun kindFor(record: MirageRecord, hint: FrameHint): String = when {
        hint == FrameHint.DOCUMENT || record.text.size >= 3 -> "DOCUMENT"
        record.text.isNotEmpty() || hint == FrameHint.TEXT -> "TEXT"
        else -> "SCENE"
    }

    /** Scene + top object names, capped so the estimate stays within budget. */
    fun summaryFor(record: MirageRecord): String {
        val parts = ArrayList<String>()
        record.scene?.background?.takeIf { it.isNotBlank() }?.let { parts.add(it.trim()) }
        val objects = record.objects.map { it.name.trim() }.filter { it.isNotEmpty() }
            .distinct().take(6)
        if (objects.isNotEmpty()) parts.add(objects.joinToString(", "))
        val firstText = record.text.firstOrNull()?.text?.trim().orEmpty()
        if (firstText.isNotEmpty()) parts.add(firstText)
        var summary = parts.joinToString("; ")
        while (summary.isNotEmpty() && tokenEstimate(summary) > MAX_SUMMARY_TOKENS) {
            val cut = summary.lastIndexOf(' ')
            if (cut <= 0) break
            summary = summary.substring(0, cut)
        }
        return summary
    }

    fun extractedTextJson(record: MirageRecord): String = JsonArray(
        record.text.map { line ->
            buildJsonObject {
                put("text", JsonPrimitive(line.text))
                line.score?.let { put("score", JsonPrimitive(it)) }
            }
        },
    ).toString()

    fun confidenceFor(record: MirageRecord): Double {
        val scores = record.objects.mapNotNull { it.score } +
            record.text.mapNotNull { it.score }
        if (scores.isEmpty()) return 0.0
        return (scores.sum() / scores.size).coerceIn(0.0, 1.0)
    }

    /** Rough prompt-token estimate (chars/4), same spirit as the request ledger. */
    fun tokenEstimate(text: String): Int = (text.length + 3) / 4

    fun ledgerSliceTokens(observations: List<SceneObservation>): Int =
        observations.sumOf { tokenEstimate(it.summary) + tokenEstimate(it.extractedTextJson) }

    fun isDuplicate(
        existing: SceneObservation,
        frameHash: Long,
        extractedTextJson: String,
        summary: String,
    ): Boolean {
        val hashClose = FrameGate.hamming(existing.frameHash, frameHash) <= DEDUPE_HASH_HAMMING
        val a = tokens(existing.extractedTextJson + " " + existing.summary)
        val b = tokens(extractedTextJson + " " + summary)
        val union = a.union(b).size.toDouble()
        val textClose = a.isNotEmpty() && b.isNotEmpty() && union > 0 &&
            a.intersect(b).size.toDouble() / union >= DEDUPE_TEXT_SIMILARITY
        return hashClose || textClose
    }

    private fun tokens(text: String): Set<String> =
        text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 2 }.toSet()
}

sealed class SceneAppendResult {
    data class Inserted(val observation: SceneObservation) : SceneAppendResult()
    data class Duplicate(val existingSeq: Long) : SceneAppendResult()
}

/**
 * Append path for the scene ledger. Synchronized: seq allocation + dedupe +
 * insert must be atomic against concurrent perception passes.
 */
class SceneLedgerRepository(private val dao: SceneLedgerDao) {
    @Suppress("LongParameterList") // One observation's worth of fields, mirrors the entity.
    @Synchronized
    fun append(
        conversationId: String,
        sessionId: String,
        record: MirageRecord,
        hint: FrameHint,
        frameHash: Long,
        nowMs: Long,
        ttlMs: Long = SceneLedger.DEFAULT_TTL_MS,
    ): SceneAppendResult {
        dao.pruneExpired(conversationId, nowMs)
        val summary = SceneLedger.summaryFor(record)
        val textJson = SceneLedger.extractedTextJson(record)
        val duplicate = dao.recentLive(conversationId, nowMs, RECENT_LIMIT)
            .firstOrNull { SceneLedger.isDuplicate(it, frameHash, textJson, summary) }
        if (duplicate != null) return SceneAppendResult.Duplicate(duplicate.seq)
        val seq = (dao.lastSeq(conversationId) ?: 0L) + 1L
        val observation = SceneObservation(
            id = "$conversationId/OBS-$seq",
            conversationId = conversationId,
            sessionId = sessionId,
            seq = seq,
            createdAt = nowMs,
            kind = SceneLedger.kindFor(record, hint),
            summary = summary,
            extractedTextJson = textJson,
            confidence = SceneLedger.confidenceFor(record),
            frameHash = frameHash,
            frameRef = null,
            pinned = false,
            expiresAt = nowMs + ttlMs,
        )
        dao.insertObservation(observation)
        return SceneAppendResult.Inserted(observation)
    }

    fun liveObservations(conversationId: String, nowMs: Long): List<SceneObservation> =
        dao.recentLive(conversationId, nowMs, Int.MAX_VALUE).reversed()

    /**
     * Ends a camera session: deletes its unpinned observations, pinned
     * rows survive. Returns rows deleted; blank ids delete nothing.
     */
    @Synchronized
    fun discardSession(conversationId: String, sessionId: String): Int {
        if (conversationId.isBlank() || sessionId.isBlank()) return 0
        return dao.deleteSession(conversationId, sessionId, includePinned = false)
    }

    /** Explicit forget of one session; pinned only when [includePinned]. */
    @Synchronized
    fun forgetSession(
        conversationId: String,
        sessionId: String,
        includePinned: Boolean = false,
    ): Int {
        if (conversationId.isBlank() || sessionId.isBlank()) return 0
        return dao.deleteSession(conversationId, sessionId, includePinned)
    }

    /** Explicit forget of a conversation's scene memory. */
    @Synchronized
    fun forgetConversation(conversationId: String, includePinned: Boolean = false): Int {
        if (conversationId.isBlank()) return 0
        return dao.deleteConversation(conversationId, includePinned)
    }

    /** Explicit forget of one observation, pinned or not (user tapped it). */
    @Synchronized
    fun forgetObservation(observationId: String): Int {
        if (observationId.isBlank()) return 0
        return dao.deleteObservation(observationId)
    }

    companion object {
        const val RECENT_LIMIT = 20
    }
}
