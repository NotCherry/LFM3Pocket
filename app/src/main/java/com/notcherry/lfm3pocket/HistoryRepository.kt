package com.notcherry.lfm3pocket

import android.database.sqlite.SQLiteException
import java.util.UUID
import java.util.concurrent.Callable

/** Owns atomic, idempotent writes for chat turns. Call from a worker thread. */
class HistoryRepository(private val database: HistoryDatabase) {
    enum class Status(val storedValue: String) {
        COMPLETED("COMPLETED"),
        CANCELLED("CANCELLED"),
        FAILED("FAILED"),
        GENERATING("GENERATING"),
        INTERRUPTED("INTERRUPTED"),
    }

    data class ToolExecution(
        val requestId: String,
        val tool: String,
        val argumentsJson: String,
        val succeeded: Boolean,
        val status: String,
        val resultText: String,
        val completedAt: Long,
    )

    data class TurnStart @JvmOverloads constructor(
        val id: String,
        val conversationId: String,
        val title: String,
        val userText: String,
        val startedAt: Long,
        val mediaRef: String? = null,
        // Ledger entry text (question + attachment note); null derives from userText.
        val ledgerText: String? = null,
    ) {
        init {
            require(id.isNotBlank() && conversationId.isNotBlank() && title.isNotBlank())
            require(startedAt >= 0)
        }
    }

    data class Turn @JvmOverloads constructor(
        val id: String,
        val conversationId: String,
        val title: String,
        val userText: String,
        val assistantText: String,
        val speechTranscript: String?,
        val status: Status,
        val completedAt: Long,
        val toolExecution: ToolExecution? = null,
        val speechTranscriptStatus: String? = null,
        val mediaRef: String? = null,
        val reasoning: String? = null,
        val toolExecutions: List<ToolExecution> = emptyList(),
        // A turn whose only output is a tool proposal awaiting Approve/Reject
        // has intentionally blank visible text (the consent card is the
        // result; a transcript line would go stale after the decision).
        // Such a turn must still complete in history, with the tool outcome
        // appended on resolution, instead of staying GENERATING forever.
        val hasToolCalls: Boolean = false,
        // Final ledger entry text (voice: final transcript); null derives from userText/speech.
        val ledgerText: String? = null,
    ) {
        init {
            require(id.isNotBlank() && conversationId.isNotBlank() && title.isNotBlank())
            require(completedAt >= 0)
            require(
                status != Status.COMPLETED || assistantText.isNotBlank() ||
                    !reasoning.isNullOrBlank() || hasToolCalls,
            )
            require(status != Status.GENERATING)
            require(speechTranscriptStatus == null || speechTranscriptStatus in setOf("AVAILABLE", "UNAVAILABLE"))
            require(speechTranscriptStatus != "AVAILABLE" || !speechTranscript.isNullOrBlank())
            require(speechTranscriptStatus != "UNAVAILABLE" || speechTranscript.isNullOrBlank())
        }
    }

    data class StoredMessage @JvmOverloads constructor(
        val role: String,
        val text: String,
        val turnId: String?,
        val turnStatus: String,
        val mediaRef: String?,
        val speechTranscript: String?,
        val speechTranscriptStatus: String?,
        val reasoning: String? = null,
        val toolOutcomes: List<ToolExecution> = emptyList(),
    )

    data class ConversationSummary(
        val summary: String,
        val summarizedMessageCount: Long,
    )

    companion object {
        const val INTERRUPTED_PLACEHOLDER = "Interrupted — tap Retry to send again."
        // ChatSession.DEFAULT_VOICE_QUESTION, duplicated to avoid a cycle.
        const val VOICE_PLACEHOLDER = "Listen to this recording and answer."
    }

    /** Persists the user turn and an empty GENERATING assistant row before inference. */
    fun beginTurn(start: TurnStart): Boolean = database.runInTransaction(Callable {
        val dao = database.history()
        if (dao.messageForTurn(start.id) != null) return@Callable false
        ensureConversation(dao, start.conversationId, start.title, start.startedAt)
        backfillLedger(dao, start.conversationId)
        val firstSequence = (dao.lastSequence(start.conversationId) ?: -1L) + 1L
        val userId = UUID.randomUUID().toString()
        dao.insertMessage(HistoryMessage(
            userId, start.conversationId, firstSequence, "user", start.userText,
            null, start.startedAt, null, Status.COMPLETED.storedValue, null, start.mediaRef,
        ))
        createLedgerEntry(dao, start.conversationId, userId,
            start.ledgerText ?: withPhotoNote(start.userText, start.mediaRef), start.startedAt)
        dao.insertMessage(HistoryMessage(
            UUID.randomUUID().toString(), start.conversationId, firstSequence + 1L, "assistant", "",
            null, start.startedAt, start.id, Status.GENERATING.storedValue, null, null,
        ))
        true
    })

    /** Streams a partial assistant reply into storage. No-op when the turn is already terminal. */
    fun updateTurnPartial(turnId: String, assistantText: String, at: Long): Boolean =
        updateTurnPartial(turnId, assistantText, null, at)

    /** Streams a partial assistant reply and optional reasoning into storage. No-op when terminal. */
    fun updateTurnPartial(turnId: String, assistantText: String, reasoning: String?, at: Long): Boolean =
        database.runInTransaction(Callable {
            val dao = database.history()
            val existing = dao.messageForTurn(turnId) ?: return@Callable false
            if (existing.turnStatus != Status.GENERATING.storedValue) return@Callable false
            // A checkpoint taken mid-tool-call must not store raw protocol
            // markup: after process death it would resurface verbatim.
            dao.updateTurnText(
                turnId,
                ModelToolBridge.stripToolCallMarkup(assistantText),
                reasoning?.takeIf { it.isNotBlank() },
            )
            dao.touchConversation(existing.conversationId, at)
            true
        })

    /**
     * Completes a turn. When [beginTurn] already wrote rows, updates them in place.
     * Otherwise inserts both messages atomically (legacy / test path).
     */
    fun completeTurn(turn: Turn): Boolean = database.runInTransaction(Callable {
        val dao = database.history()
        val storedAssistantText = ModelToolBridge.stripToolCallMarkup(turn.assistantText)
        val storedReasoning = turn.reasoning?.takeIf { it.isNotBlank() }
        val allExecutions = LinkedHashMap<String, ToolExecution>()
        turn.toolExecution?.let { allExecutions.putIfAbsent(it.requestId, it) }
        for (execution in turn.toolExecutions) {
            allExecutions.putIfAbsent(execution.requestId, execution)
        }
        val existing = dao.messageForTurn(turn.id)
        if (existing != null) {
            if (existing.turnStatus != Status.GENERATING.storedValue
                && existing.turnStatus != Status.INTERRUPTED.storedValue) {
                return@Callable false
            }
            ensureConversation(dao, turn.conversationId, turn.title, turn.completedAt)
            dao.updateTurn(turn.id, storedAssistantText, storedReasoning, turn.status.storedValue)
            val user = dao.messageAt(existing.conversationId, existing.sequence - 1L)
            if (user != null && user.role == "user") {
                dao.updateSpeech(user.id, turn.speechTranscript, turn.speechTranscriptStatus)
                finalizeLedgerEntry(dao, existing.conversationId, user, turn)
            }
            insertToolOutcomes(dao, existing.id, allExecutions.values)
            dao.touchConversation(turn.conversationId, turn.completedAt)
            return@Callable true
        }

        ensureConversation(dao, turn.conversationId, turn.title, turn.completedAt)
        backfillLedger(dao, turn.conversationId)
        val firstSequence = (dao.lastSequence(turn.conversationId) ?: -1L) + 1L
        val userId = UUID.randomUUID().toString()
        val assistantId = UUID.randomUUID().toString()
        dao.insertMessage(HistoryMessage(
            userId, turn.conversationId, firstSequence, "user", turn.userText,
            turn.speechTranscript, turn.completedAt, null, Status.COMPLETED.storedValue,
            turn.speechTranscriptStatus, turn.mediaRef,
        ))
        createLedgerEntry(dao, turn.conversationId, userId, turn.ledgerText
            ?: ledgerSourceText(turn.userText, turn.speechTranscript, turn.mediaRef), turn.completedAt)
        dao.insertMessage(HistoryMessage(
            assistantId, turn.conversationId, firstSequence + 1L, "assistant", storedAssistantText,
            null, turn.completedAt, turn.id, turn.status.storedValue, null, null, storedReasoning,
        ))
        insertToolOutcomes(dao, assistantId, allExecutions.values)
        true
    })

    /**
     * Inserts outcomes not already attached to [messageId]. A requestId owned by
     * another message still inserts and rolls the whole turn back on the unique
     * constraint, preserving completeTurn atomicity.
     */
    private fun insertToolOutcomes(dao: HistoryDao, messageId: String, executions: Collection<ToolExecution>) {
        for (execution in executions) {
            val existingOutcome = dao.toolOutcome(execution.requestId)
            if (existingOutcome == null || existingOutcome.messageId != messageId) {
                dao.insertToolOutcome(HistoryToolOutcome(
                    UUID.randomUUID().toString(), messageId, execution.requestId, execution.tool,
                    execution.argumentsJson, execution.succeeded, execution.status, execution.resultText,
                    execution.completedAt,
                ))
            }
        }
    }

    /** Marks in-flight GENERATING assistant rows created before [cutoffAt] as INTERRUPTED after process death. */
    fun markInterruptedGenerations(cutoffAt: Long): Int = database.runInTransaction(Callable {
        val dao = database.history()
        val affectedConversations = dao.generatingConversationIds(cutoffAt)
        val changed = dao.markGeneratingInterrupted(INTERRUPTED_PLACEHOLDER, cutoffAt)
        if (changed > 0) {
            for (conversationId in affectedConversations) {
                dao.touchConversation(conversationId, cutoffAt)
            }
        }
        changed
    })

    fun messages(conversationId: String): List<StoredMessage> {
        val dao = database.history()
        val outcomesByMsg = dao.toolOutcomes(conversationId).groupBy { it.messageId }
        return dao.messages(conversationId).map { msg ->
            val outcomes = outcomesByMsg[msg.id].orEmpty().map {
                ToolExecution(
                    it.requestId, it.tool, it.argumentsJson, it.succeeded,
                    it.status, it.resultText, it.completedAt,
                )
            }
            StoredMessage(
                msg.role, msg.text, msg.turnId, msg.turnStatus, msg.mediaRef,
                msg.speechTranscript, msg.speechTranscriptStatus, msg.reasoning, outcomes,
            )
        }
    }

    /** Offline full-text search across saved message text and speech transcripts. */
    fun searchMessages(query: String): List<HistorySearchHit> {
        val match = HistoryFtsQuery.toMatchExpression(query) ?: return emptyList()
        return try {
            val dao = database.history()
            val primary = dao.searchMessages(match)
            val fallbacks = HistoryFtsQuery.toStrokeFallbackExpressions(query)
            if (fallbacks.isEmpty()) return primary
            val seen = LinkedHashMap<String, HistorySearchHit>()
            for (hit in primary) seen.putIfAbsent(hit.messageId, hit)
            for (expr in fallbacks) {
                if (seen.size >= 100) break
                for (hit in dao.searchMessages(expr)) {
                    if (seen.size >= 100) break
                    seen.putIfAbsent(hit.messageId, hit)
                }
            }
            seen.values.sortedByDescending { it.conversationUpdatedAt }
        } catch (_: SQLiteException) {
            emptyList()
        }
    }

    /** Compacts FTS segment lists after bulk deletes (e.g. delete all history). */
    fun optimizeMessagesFts() {
        try {
            database.history().optimizeMessagesFts()
        } catch (_: SQLiteException) {
            // Best-effort maintenance; search still works without optimize.
        }
    }

    fun conversationSummary(conversationId: String): ConversationSummary? =
        database.history().conversation(conversationId)?.let {
            ConversationSummary(it.summary.orEmpty(), it.summarizedMessageCount)
        }

    fun updateConversationSummary(conversationId: String, title: String, summary: String?, summarizedCount: Long, at: Long): Boolean =
        database.runInTransaction(Callable {
            val dao = database.history()
            ensureConversation(dao, conversationId, title, at)
            dao.updateSummary(conversationId, summary?.takeIf { it.isNotBlank() }, summarizedCount.coerceAtLeast(0L), at) > 0
        })

    /** Records an action outcome after consent/execution, attaching it to the latest reply when available. */
    fun appendToolOutcome(conversationId: String, title: String, execution: ToolExecution): Boolean =
        database.runInTransaction(Callable {
            val dao = database.history()
            if (dao.toolOutcome(execution.requestId) != null) return@Callable false
            ensureConversation(dao, conversationId, title, execution.completedAt)
            val target = dao.latestAssistant(conversationId) ?: run {
                val sequence = (dao.lastSequence(conversationId) ?: -1L) + 1L
                val id = UUID.randomUUID().toString()
                dao.insertMessage(HistoryMessage(id, conversationId, sequence, "tool", execution.resultText,
                    null, execution.completedAt))
                dao.messages(conversationId).last()
            }
            dao.insertToolOutcome(HistoryToolOutcome(
                UUID.randomUUID().toString(), target.id, execution.requestId, execution.tool,
                execution.argumentsJson, execution.succeeded, execution.status, execution.resultText,
                execution.completedAt,
            ))
            true
        })

    /**
     * Ledger entries for a conversation, backfilling legacy user messages
     * deterministically first (idempotent via unique sourceMessageId).
     * Compaction/summary writes never touch the ledger.
     */
    fun ledgerEntries(conversationId: String): List<RequestLedger.Entry> =
        database.runInTransaction(Callable {
            val dao = database.history()
            backfillLedger(dao, conversationId)
            dao.ledgerEntries(conversationId).map {
                RequestLedger.Entry(it.seq, it.verbatimText, it.kind, it.status, it.pinned)
            }
        })

    /** Creates or finalises (voice transcript) the ledger entry for a begun turn. */
    private fun finalizeLedgerEntry(
        dao: HistoryDao, conversationId: String, user: HistoryMessage, turn: Turn,
    ) {
        val finalText = turn.ledgerText
            ?: ledgerSourceText(turn.userText, turn.speechTranscript, user.mediaRef)
        if (dao.ledgerEntryForSource(user.id) == null) backfillLedger(dao, conversationId)
        val entry = dao.ledgerEntryForSource(user.id)
        if (entry == null) {
            createLedgerEntry(dao, conversationId, user.id, finalText, turn.completedAt)
        } else if (entry.verbatimText != RequestLedger.normalize(finalText)) {
            updateLedgerEntryText(dao, entry, finalText, turn.completedAt)
        }
    }

    private fun withPhotoNote(text: String, mediaRef: String?): String =
        if (mediaRef.isNullOrBlank()) text else "$text [+1 photo]"

    /** Voice turns store a placeholder question; the final transcript is the request. */
    private fun ledgerSourceText(userText: String, speechTranscript: String?, mediaRef: String?): String {
        val base = if (!speechTranscript.isNullOrBlank() &&
            (userText.isBlank() || userText == VOICE_PLACEHOLDER)) speechTranscript else userText
        return withPhotoNote(base, mediaRef)
    }

    private fun backfillLedger(dao: HistoryDao, conversationId: String) {
        val existing = dao.ledgerEntries(conversationId).map { it.sourceMessageId }.toSet()
        for (message in dao.messages(conversationId)) {
            if (message.role != "user" || message.id in existing) continue
            createLedgerEntry(dao, conversationId, message.id,
                ledgerSourceText(message.text, message.speechTranscript, message.mediaRef),
                message.createdAt)
        }
    }

    private fun createLedgerEntry(
        dao: HistoryDao, conversationId: String, sourceMessageId: String, rawText: String, at: Long,
    ) {
        if (dao.ledgerEntryForSource(sourceMessageId) != null) return
        val prior = dao.ledgerEntries(conversationId).map {
            RequestLedger.Entry(it.seq, it.verbatimText, it.kind, it.status, it.pinned)
        }
        val entry = RequestLedger.entry((dao.lastLedgerSeq(conversationId) ?: 0L) + 1L, rawText)
        dao.insertLedgerEntry(HistoryLedgerEntry(
            UUID.randomUUID().toString(), conversationId, sourceMessageId, entry.seq,
            entry.text, entry.kind, entry.status, entry.pinned, at, at,
        ))
        applyLedgerClosures(dao, conversationId, prior, rawText, at)
    }

    private fun updateLedgerEntryText(dao: HistoryDao, existing: HistoryLedgerEntry, rawText: String, at: Long) {
        val entry = RequestLedger.entry(existing.seq, rawText)
        dao.updateLedgerText(existing.id, entry.text, entry.kind, entry.pinned, at)
        val prior = dao.ledgerEntries(existing.conversationId)
            .filter { it.seq < existing.seq }
            .map { RequestLedger.Entry(it.seq, it.verbatimText, it.kind, it.status, it.pinned) }
        applyLedgerClosures(dao, existing.conversationId, prior, rawText, at)
    }

    private fun applyLedgerClosures(
        dao: HistoryDao, conversationId: String, prior: List<RequestLedger.Entry>, rawText: String, at: Long,
    ) {
        for ((seq, status) in RequestLedger.closureTargets(prior, rawText)) {
            dao.updateLedgerStatus(conversationId, seq, status, at)
        }
    }

    private fun ensureConversation(dao: HistoryDao, id: String, title: String, at: Long) {
        val existing = dao.conversation(id)
        if (existing == null) {
            dao.insertConversation(HistoryConversation(id, title, at, at))
        } else {
            dao.touchConversation(id, at)
        }
    }
}
