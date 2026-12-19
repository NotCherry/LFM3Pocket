package com.notcherry.lfm3pocket

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * On-device persistence for Reflex Compiler traces and compiled policies.
 *
 * Shadow-first contract: recording traces never executes anything, and
 * refreshing candidates never changes a policy's state — installing stays an
 * explicit user action. Long argument values are dropped, never stored.
 */
class ReflexStore(
    private val readJson: Supplier<String>,
    private val writeJson: Consumer<String>,
) {
    @Serializable
    private data class State(
        val events: List<ReflexEvent> = emptyList(),
        val policies: List<ReflexPolicy> = emptyList(),
    )

    @Synchronized
    fun events(): List<ReflexEvent> = load().events

    @Synchronized
    fun policies(): List<ReflexPolicy> = load().policies

    /** Progress toward the first candidate, from the stored traces. */
    @Synchronized
    fun progress(): ReflexProgress = ReflexCompiler.progress(load().events)

    @Synchronized
    fun record(event: ReflexEvent) {
        val sanitized = sanitize(event) ?: return
        val state = load()
        val events = (state.events + sanitized).takeLast(MAX_EVENTS)
        save(state.copy(events = events))
    }

    /** Recompiles candidates from traces, preserving state/version/shadow stats. */
    @Synchronized
    fun refreshCandidates(nowMs: Long): List<ReflexPolicy> {
        val state = load()
        val compiled = ReflexCompiler.compileAll(state.events, nowMs)
        val existingById = state.policies.associateBy { it.id }
        val merged = compiled.map { candidate ->
            val existing = existingById[candidate.id]
            if (existing == null) {
                candidate
            } else {
                candidate.copy(
                    state = existing.state,
                    version = existing.version,
                    shadowAgreements = existing.shadowAgreements,
                    shadowDisagreements = existing.shadowDisagreements,
                    createdAtMs = existing.createdAtMs,
                )
            }
        }
        val kept = state.policies.filter { policy ->
            policy.state != ReflexState.CANDIDATE && merged.none { it.id == policy.id }
        }
        val policies = (kept + merged).take(MAX_POLICIES)
        save(state.copy(policies = policies))
        return policies
    }

    @Synchronized
    fun updatePolicy(policy: ReflexPolicy) {
        val state = load()
        val policies = state.policies.map { if (it.id == policy.id) policy else it }
        save(state.copy(policies = policies))
    }

    /** Forgets all traces; compiled policies stay until rolled back/removed. */
    @Synchronized
    fun clearTraces() {
        save(load().copy(events = emptyList()))
    }

    private fun sanitize(event: ReflexEvent): ReflexEvent? {
        if (event.tool.isBlank() || event.sessionId.isBlank()) return null
        val arguments = event.arguments.filterValues { it.length <= MAX_ARGUMENT_CHARS }
        return event.copy(arguments = arguments)
    }

    private fun load(): State {
        val text = readJson.get()
        if (text.isNullOrBlank()) return State()
        return try {
            json.decodeFromString<State>(text)
        } catch (_: Exception) {
            State()
        }
    }

    private fun save(state: State) {
        writeJson.accept(json.encodeToString(state))
    }

    companion object {
        const val MAX_EVENTS = 500
        const val MAX_POLICIES = 16
        const val MAX_ARGUMENT_CHARS = 120
        private val json = Json { ignoreUnknownKeys = true }
    }
}
