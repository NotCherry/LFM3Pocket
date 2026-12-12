package com.notcherry.lfm3pocket.telemetry

import java.util.EnumMap

/**
 * Thread-safe live Feature Health Matrix tracking what is working vs. degraded/failed across
 * all 14 Hanami subsystems (ADR 0067).
 */
class FeatureHealthRegistry(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private class MutableState(val subsystem: SubsystemId) {
        var status: HealthStatus = HealthStatus.UNKNOWN
        var okCount: Int = 0
        var failCount: Int = 0
        var consecutiveFails: Int = 0
        var lastOkMs: Long = 0L
        var lastFailMs: Long = 0L
        var lastLatencyMs: Long = 0L
        var activeBackend: String = ""
        var lastErrorCode: String = ""
        var lastErrorDetail: String = ""

        fun toSnapshot(): SubsystemHealthSnapshot = SubsystemHealthSnapshot(
            subsystem = subsystem,
            status = status,
            okCount = okCount,
            failCount = failCount,
            lastOkMs = lastOkMs,
            lastFailMs = lastFailMs,
            lastLatencyMs = lastLatencyMs,
            activeBackend = activeBackend,
            lastErrorCode = lastErrorCode,
            lastErrorDetail = lastErrorDetail,
        )
    }

    private val lock = Any()
    private val states: EnumMap<SubsystemId, MutableState> = EnumMap(SubsystemId::class.java)

    init {
        SubsystemId.entries.forEach { states[it] = MutableState(it) }
    }

    fun recordSuccess(
        subsystem: SubsystemId,
        latencyMs: Long = 0L,
        backend: String = "",
    ): SubsystemHealthSnapshot = synchronized(lock) {
        val state = states.getValue(subsystem)
        state.status = HealthStatus.HEALTHY
        state.okCount += 1
        state.consecutiveFails = 0
        state.lastOkMs = clockMs()
        if (latencyMs > 0L) state.lastLatencyMs = latencyMs
        if (backend.isNotBlank()) {
            state.activeBackend = TelemetryPrivacyGuard.sanitizeShort(backend, 64)
        }
        state.lastErrorCode = ""
        state.lastErrorDetail = ""
        state.toSnapshot()
    }

    /**
     * Records a subsystem failure. Returns true if this call transitioned the subsystem into
     * FAILED (either first failure without prior success, or >= 2 consecutive failures) so callers
     * can emit a high-signal runtime error alert.
     */
    fun recordFailure(
        subsystem: SubsystemId,
        errorCode: String,
        detail: String = "",
        latencyMs: Long = 0L,
        backend: String = "",
    ): Pair<SubsystemHealthSnapshot, Boolean> = synchronized(lock) {
        val state = states.getValue(subsystem)
        val prevStatus = state.status
        state.failCount += 1
        state.consecutiveFails += 1
        state.lastFailMs = clockMs()
        if (latencyMs > 0L) state.lastLatencyMs = latencyMs
        if (backend.isNotBlank()) {
            state.activeBackend = TelemetryPrivacyGuard.sanitizeShort(backend, 64)
        }
        state.lastErrorCode = TelemetryPrivacyGuard.sanitizeShort(errorCode.ifBlank { "ERROR" }, 64)
        state.lastErrorDetail = TelemetryPrivacyGuard.sanitizeShort(detail, 200)
        state.status = if (state.okCount == 0 || state.consecutiveFails >= 2) {
            HealthStatus.FAILED
        } else {
            HealthStatus.DEGRADED
        }
        val escalated = state.status == HealthStatus.FAILED && prevStatus != HealthStatus.FAILED
        state.toSnapshot() to escalated
    }

    fun snapshotAll(): List<SubsystemHealthSnapshot> = synchronized(lock) {
        SubsystemId.entries.map { states.getValue(it).toSnapshot() }
    }

    fun summaryLine(): String = synchronized(lock) {
        var healthy = 0
        var degraded = 0
        var failed = 0
        var untested = 0
        SubsystemId.entries.forEach { id ->
            when (states.getValue(id).status) {
                HealthStatus.HEALTHY -> healthy++
                HealthStatus.DEGRADED -> degraded++
                HealthStatus.FAILED -> failed++
                HealthStatus.UNKNOWN -> untested++
            }
        }
        "$healthy healthy · $degraded degraded · $failed failed · $untested untested"
    }

    fun clear() = synchronized(lock) {
        SubsystemId.entries.forEach { states[it] = MutableState(it) }
    }
}
