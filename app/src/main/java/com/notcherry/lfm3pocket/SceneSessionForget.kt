package com.notcherry.lfm3pocket

/**
 * Session discard / forget rules for the scene ledger (issue #583 PR5).
 *
 * Two different user intents, kept distinct:
 * - **Discard** ends a camera session: its unpinned observations go away,
 *   pinned ones survive — pinning was an explicit "keep this", and ending
 *   a session must not silently override it.
 * - **Forget** is the explicit delete: it may include pinned rows, but
 *   only when the caller says so ([includePinned]), never by default.
 *
 * [plan] is pure so a UI can preview exactly what would be deleted (and
 * what pinned rows would be kept) before confirming; the repository
 * methods in [SceneLedgerRepository] execute the same scopes in SQL.
 * Blank ids never match anything: a missing session id must not become a
 * delete-everything.
 */
object SceneSessionForget {
    sealed class Scope {
        data class Session(val conversationId: String, val sessionId: String) : Scope()
        data class Conversation(val conversationId: String) : Scope()
        data class Observation(val observationId: String) : Scope()
        data class Expired(val conversationId: String, val nowMs: Long) : Scope()
    }

    data class Plan(
        val deleteIds: List<String>,
        /** Pinned rows in scope that survive because includePinned was false. */
        val keptPinnedIds: List<String>,
    ) {
        val deleteCount: Int get() = deleteIds.size
    }

    fun plan(
        observations: List<SceneObservation>,
        scope: Scope,
        includePinned: Boolean = false,
    ): Plan {
        val inScope = observations.filter { matches(it, scope) }
        val delete = inScope.filter { includePinned || !it.pinned }
        val keptPinned = if (includePinned) {
            emptyList()
        } else {
            inScope.filter { it.pinned }
        }
        return Plan(
            deleteIds = delete.map { it.id }.sorted(),
            keptPinnedIds = keptPinned.map { it.id }.sorted(),
        )
    }

    private fun matches(observation: SceneObservation, scope: Scope): Boolean =
        when (scope) {
            is Scope.Session ->
                scope.conversationId.isNotBlank() && scope.sessionId.isNotBlank() &&
                    observation.conversationId == scope.conversationId &&
                    observation.sessionId == scope.sessionId
            is Scope.Conversation ->
                scope.conversationId.isNotBlank() &&
                    observation.conversationId == scope.conversationId
            is Scope.Observation ->
                scope.observationId.isNotBlank() && observation.id == scope.observationId
            is Scope.Expired ->
                scope.conversationId.isNotBlank() &&
                    observation.conversationId == scope.conversationId &&
                    !observation.pinned && observation.expiresAt <= scope.nowMs
        }
}
