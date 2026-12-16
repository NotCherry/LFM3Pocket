package com.notcherry.lfm3pocket

import android.content.ComponentCallbacks2

/**
 * Pure decision predicates extracted verbatim from ModelRuntime
 * (Kotlin-first batch 60).
 *
 * Every function depends only on its parameters (plus the compile-time
 * [ComponentCallbacks2] trim-level constants), so the prewarm / trim /
 * model-switch / restore flows in ModelRuntime are untouched: it keeps
 * thin delegates with the original signatures and call sites are
 * unchanged. Java `String.isBlank()` semantics are preserved via
 * [Character.isWhitespace] (a non-breaking space is not blank).
 */
internal object ModelRuntimeDecisions {
    /**
     * Decides whether idle background KV pre-warming of the tool system prompt is safe.
     * Skips pre-warm on tight-RAM devices (< 2560 MB free after load), under lowMemory,
     * within 60 s of a memory trim, or when neither web search nor workspace tools are active
     * (so casual offline chat is not penalized with wasted KV allocation).
     */
    @Suppress("ReturnCount") // Verbatim Java guard returns.
    @JvmStatic
    fun shouldPrewarmSystemPrompt(
        lowMemory: Boolean,
        availRamMb: Long,
        toolModeLikely: Boolean,
        nowMs: Long,
        lastKvReleaseMs: Long,
    ): Boolean {
        if (!toolModeLikely || lowMemory || availRamMb < 2560L) return false
        if (lastKvReleaseMs > 0L) {
            val sinceTrim = nowMs - lastKvReleaseMs
            if (sinceTrim >= 0L && sinceTrim < 60_000L) return false
        }
        return true
    }

    /**
     * Never overwrite a persisted model path or SAF `content://` URI with a transient
     * `/proc/self/fd/NN` descriptor path that becomes invalid after process restart.
     */
    @JvmStatic
    fun shouldPersistModelPath(path: String?): Boolean =
        path != null && path.isNotEmpty() && !path.startsWith("/proc/self/fd/")

    @JvmStatic
    fun canSwitchModelNow(
        loading: Boolean,
        unloading: Boolean,
        generating: Boolean,
        voiceOrSpeechBusy: Boolean,
    ): Boolean = !loading && !unloading && !generating && !voiceOrSpeechBusy

    /** Pure staleness check for async Room restores against conversation switches and clears. */
    @Suppress("ReturnCount", "LongParameterList") // Verbatim Java guards/signature.
    @JvmStatic
    fun shouldApplyRestore(
        requestedId: String?,
        activeId: String?,
        requestedConversationEpoch: Int,
        activeConversationEpoch: Int,
        requestedSessionEpoch: Int,
        activeSessionEpoch: Int,
    ): Boolean {
        // Java String.isBlank(): Character.isWhitespace only (NBSP is not blank).
        if (requestedId == null || requestedId.all { Character.isWhitespace(it) }) return false
        if (requestedSessionEpoch != activeSessionEpoch) return false
        if (requestedConversationEpoch != activeConversationEpoch) return false
        return requestedId == activeId
    }

    /**
     * Only shed the KV/hybrid session on actual memory pressure — never on routine
     * `TRIM_MEMORY_UI_HIDDEN` (20), `TRIM_MEMORY_BACKGROUND` (40), or
     * `TRIM_MEMORY_RUNNING_LOW` (10) fired whenever the user switches apps or locks the screen.
     */
    @JvmStatic
    fun shouldReleaseKvForTrim(level: Int): Boolean =
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE

    /**
     * Decides whether a memory trim should escalate to unloading the model weights.
     * When `keepLoaded` is enabled, prefer releasing the KV session first (Stage 1)
     * and only unload weights if the kernel reports `lowMemory`, a second critical trim
     * arrives within 60 seconds, or the process has no active foreground service / low headroom.
     */
    @Suppress("ReturnCount", "LongParameterList", "ComplexCondition")
    // Verbatim Java guard returns, signature, and debounce condition.
    @JvmStatic
    fun shouldEscalateTrimToUnload(
        level: Int,
        keepLoaded: Boolean,
        fgsActive: Boolean,
        systemLowMemory: Boolean,
        availRamMb: Long,
        nowMs: Long,
        lastKvReleaseMs: Long,
    ): Boolean {
        val complete = level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        val critical = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (!complete && !critical) return false
        if (!keepLoaded) return true
        if (systemLowMemory) return true
        if (complete) {
            return !(fgsActive && availRamMb >= 512L)
        }
        // TRIM_MEMORY_RUNNING_CRITICAL while keepLoaded is on: shed KV first; escalate only if
        // pressure repeats after a short debounce window (OEMs like ColorOS/Realme often fire
        // duplicate trim=15 bursts within <1s even with >1 GB free RAM).
        val sinceKvRelease = nowMs - lastKvReleaseMs
        if (lastKvReleaseMs > 0L && sinceKvRelease >= 0L && sinceKvRelease < 3_000L && availRamMb >= 512L) {
            return false
        }
        return lastKvReleaseMs > 0L && sinceKvRelease <= 60_000L
    }
}
