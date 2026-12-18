package com.notcherry.lfm3pocket

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/**
 * Compiles repeated tool traces into micro-policies (10–200 KB) and validates
 * them on held-out traces before the user ever sees an install button.
 *
 * Pipeline: mine repeated sequences → align occurrences → pin constants, slot
 * the rest → held-out validation → shadow mode → explicit user install.
 * A prefix that does not match the pattern is an exception: the reflex stays
 * silent and the big model handles it.
 */
object ReflexCompiler {
    const val MIN_SUPPORT = 3
    const val MIN_PATTERN_LENGTH = 2
    const val MAX_PATTERN_LENGTH = 5
    const val MAX_POLICY_BYTES = 200 * 1024
    const val MAX_CONSTANT_CHARS = 120
    const val INSTALL_MIN_ACCURACY = 0.9

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Finds the strongest repeated successful sequence across sessions and
     * compiles it. Returns null when nothing repeats enough to be a reflex.
     */
    fun compile(events: List<ReflexEvent>, nowMs: Long = 0L): ReflexPolicy? {
        val sessions = successfulSessions(events)
        val pattern = minePattern(sessions) ?: return null
        val occurrences = occurrencesOf(sessions, pattern)
        if (occurrences.size < MIN_SUPPORT) return null
        val splitAt = maxOf(1, (occurrences.size * 2) / 3)
        val train = occurrences.take(splitAt)
        val heldOut = occurrences.drop(splitAt).ifEmpty { occurrences.takeLast(1) }
        val steps = compileSteps(train, pattern)
        val (correct, total) = validate(steps, heldOut)
        val policy = ReflexPolicy(
            id = policyId(pattern),
            steps = steps,
            support = occurrences.size,
            heldOutTotal = total,
            heldOutCorrect = correct,
            rejectionRate = rejectionRate(events, pattern),
            sizeBytes = 0,
            createdAtMs = nowMs,
        )
        val sized = policy.copy(sizeBytes = serializedSize(policy))
        return sized.takeIf { it.sizeBytes <= MAX_POLICY_BYTES }
    }

    /** All compilable candidates, strongest first, deduplicated by pattern. */
    fun compileAll(events: List<ReflexEvent>, nowMs: Long = 0L): List<ReflexPolicy> {
        val sessions = successfulSessions(events)
        return candidatePatterns(sessions)
            .mapNotNull { pattern -> compilePattern(events, sessions, pattern, nowMs) }
            .sortedWith(compareByDescending<ReflexPolicy> { it.support * it.steps.size }
                .thenByDescending { it.heldOutAccuracy })
            .distinctBy { it.id }
    }

    private fun compilePattern(
        events: List<ReflexEvent>,
        sessions: List<List<ReflexEvent>>,
        pattern: List<String>,
        nowMs: Long,
    ): ReflexPolicy? {
        val occurrences = occurrencesOf(sessions, pattern)
        if (occurrences.size < MIN_SUPPORT) return null
        val splitAt = maxOf(1, (occurrences.size * 2) / 3)
        val steps = compileSteps(occurrences.take(splitAt), pattern)
        val heldOut = occurrences.drop(splitAt).ifEmpty { occurrences.takeLast(1) }
        val (correct, total) = validate(steps, heldOut)
        val policy = ReflexPolicy(
            id = policyId(pattern),
            steps = steps,
            support = occurrences.size,
            heldOutTotal = total,
            heldOutCorrect = correct,
            rejectionRate = rejectionRate(events, pattern),
            sizeBytes = 0,
            createdAtMs = nowMs,
        )
        return policy.copy(sizeBytes = serializedSize(policy))
            .takeIf { it.sizeBytes <= MAX_POLICY_BYTES }
    }

    /**
     * Shadow-mode prediction: given the steps already taken in this session,
     * what does the reflex expect next? Null means exception — wake the model.
     */
    fun predictNext(policy: ReflexPolicy, prefix: List<ReflexEvent>): ReflexStep? {
        if (prefix.isEmpty() || prefix.size >= policy.steps.size) return null
        val matches = prefix.withIndex().all { (index, event) ->
            val step = policy.steps[index]
            event.tool == step.tool && step.constants.all { (key, value) ->
                event.arguments[key] == value
            }
        }
        return if (matches) policy.steps[prefix.size] else null
    }

    /** Scores one shadow observation; exceptions are neither agreement nor error. */
    fun shadowVerdict(
        policy: ReflexPolicy,
        prefix: List<ReflexEvent>,
        actualNext: ReflexEvent,
    ): ShadowVerdict {
        val predicted = predictNext(policy, prefix)
            ?: return ShadowVerdict(null, actualNext.tool, agreed = false, exception = true)
        return ShadowVerdict(
            predictedTool = predicted.tool,
            actualTool = actualNext.tool,
            agreed = predicted.tool == actualNext.tool,
            exception = false,
        )
    }

    fun recordShadow(policy: ReflexPolicy, verdict: ShadowVerdict): ReflexPolicy = when {
        verdict.exception -> policy
        verdict.agreed -> policy.copy(shadowAgreements = policy.shadowAgreements + 1)
        else -> policy.copy(shadowDisagreements = policy.shadowDisagreements + 1)
    }

    /** CANDIDATE → SHADOW. Shadow only observes; it never proposes or executes. */
    fun startShadow(policy: ReflexPolicy): ReflexPolicy {
        check(policy.state == ReflexState.CANDIDATE || policy.state == ReflexState.ROLLED_BACK) {
            "Only a candidate or rolled-back reflex can enter shadow mode"
        }
        return policy.copy(state = ReflexState.SHADOW, version = policy.version + 1)
    }

    /**
     * SHADOW/CANDIDATE → INSTALLED, only with explicit user acceptance and
     * held-out evidence. Installed reflexes still propose through
     * [ToolCoordinator]; Approve/Reject is never bypassed.
     */
    fun install(policy: ReflexPolicy, userAccepted: Boolean): ReflexPolicy {
        check(userAccepted) { "Installing a reflex requires explicit user acceptance" }
        check(policy.state == ReflexState.CANDIDATE || policy.state == ReflexState.SHADOW) {
            "Only a candidate or shadow reflex can be installed"
        }
        check(policy.heldOutTotal > 0 && policy.heldOutAccuracy >= INSTALL_MIN_ACCURACY) {
            "Held-out accuracy below install threshold"
        }
        return policy.copy(state = ReflexState.INSTALLED, version = policy.version + 1)
    }

    /** Any state → ROLLED_BACK. Rollback is always allowed, no questions asked. */
    fun rollback(policy: ReflexPolicy): ReflexPolicy =
        policy.copy(state = ReflexState.ROLLED_BACK, version = policy.version + 1)

    fun serializedSize(policy: ReflexPolicy): Int =
        json.encodeToString(policy).toByteArray(Charsets.UTF_8).size

    fun serialize(policy: ReflexPolicy): String = json.encodeToString(policy)

    fun deserialize(text: String): ReflexPolicy? =
        runCatching { json.decodeFromString<ReflexPolicy>(text) }.getOrNull()

    private fun successfulSessions(events: List<ReflexEvent>): List<List<ReflexEvent>> =
        events.groupBy { it.sessionId }
            .values
            .map { session -> session.sortedBy { it.timestampMs }.filter { it.succeeded } }
            .filter { it.size >= MIN_PATTERN_LENGTH }

    private fun candidatePatterns(sessions: List<List<ReflexEvent>>): List<List<String>> {
        val counts = HashMap<List<String>, Int>()
        for (session in sessions) {
            val tools = session.map { it.tool }
            for (length in MIN_PATTERN_LENGTH..MAX_PATTERN_LENGTH) {
                for (start in 0..tools.size - length) {
                    val pattern = tools.subList(start, start + length)
                    counts[pattern] = (counts[pattern] ?: 0) + 1
                }
            }
        }
        return counts.entries
            .filter { it.value >= MIN_SUPPORT }
            .sortedWith(compareByDescending<Map.Entry<List<String>, Int>> { it.value * it.key.size }
                .thenByDescending { it.key.size })
            .map { it.key }
            .take(MAX_CANDIDATES)
    }

    private fun minePattern(sessions: List<List<ReflexEvent>>): List<String>? =
        candidatePatterns(sessions).firstOrNull()

    private fun occurrencesOf(
        sessions: List<List<ReflexEvent>>,
        pattern: List<String>,
    ): List<List<ReflexEvent>> {
        val out = ArrayList<List<ReflexEvent>>()
        for (session in sessions) {
            val tools = session.map { it.tool }
            for (start in 0..tools.size - pattern.size) {
                if (tools.subList(start, start + pattern.size) == pattern) {
                    out.add(session.subList(start, start + pattern.size))
                }
            }
        }
        return out.sortedBy { it.first().timestampMs }
    }

    private fun compileSteps(
        train: List<List<ReflexEvent>>,
        pattern: List<String>,
    ): List<ReflexStep> = pattern.indices.map { index ->
        val stepEvents = train.map { it[index] }
        val keys = stepEvents.flatMap { it.arguments.keys }.toSet()
        val constants = HashMap<String, String>()
        val slots = ArrayList<String>()
        for (key in keys) {
            val values = stepEvents.map { it.arguments[key] }.toSet()
            val only = values.singleOrNull()
            if (only != null && only.length <= MAX_CONSTANT_CHARS) {
                constants[key] = only
            } else {
                slots.add(key)
            }
        }
        ReflexStep(
            tool = pattern[index],
            constants = constants,
            slots = slots.sorted(),
            confirmRisk = stepEvents.any { it.confirmRisk },
        )
    }

    /** Held-out: predict each next step from its prefix; count exact tool matches. */
    private fun validate(
        steps: List<ReflexStep>,
        heldOut: List<List<ReflexEvent>>,
    ): Pair<Int, Int> {
        val probe = ReflexPolicy(
            id = "probe", steps = steps, support = 0,
            heldOutTotal = 0, heldOutCorrect = 0, rejectionRate = 0.0, sizeBytes = 0,
        )
        var correct = 0
        var total = 0
        for (occurrence in heldOut) {
            for (prefixLength in 1 until occurrence.size) {
                val predicted = predictNext(probe, occurrence.take(prefixLength))
                total++
                if (predicted?.tool == occurrence[prefixLength].tool) correct++
            }
        }
        return correct to total
    }

    private fun rejectionRate(events: List<ReflexEvent>, pattern: List<String>): Double {
        val relevant = events.filter { it.tool in pattern }
        if (relevant.isEmpty()) return 0.0
        return relevant.count { it.decision == ReflexDecision.REJECTED }.toDouble() / relevant.size
    }

    private fun policyId(pattern: List<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(pattern.joinToString(">").toByteArray(Charsets.UTF_8))
        return "reflex-" + digest.take(6).joinToString("") { "%02x".format(it) }
    }

    private const val MAX_CANDIDATES = 8
}
