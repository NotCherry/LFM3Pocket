package com.notcherry.lfm3pocket.telemetry

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom

/**
 * Persistent configuration store for Hanami's always-on {@code ntfy.sh} telemetry (ADR 0067).
 *
 * Uses a private random topic on {@code https://ntfy.sh/<topic>} with zero auth UI overhead,
 * plus an optional Developer Mode topic override and a rotatable random per-install correlation ID
 * (never hardware IMEI or Android ID).
 */
class TelemetryConfigStore(
    private val prefs: SharedPreferences,
    private val defaultTopic: String = TelemetryBuildConfig.DEFAULT_NTFY_TOPIC,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    fun activeTopic(): String {
        val override = prefs.getString(KEY_TOPIC_OVERRIDE, "")?.trim().orEmpty()
        if (isValidTopic(override)) return override
        return if (isValidTopic(defaultTopic)) defaultTopic else FALLBACK_TOPIC
    }

    fun hasCustomTopicOverride(): Boolean {
        val override = prefs.getString(KEY_TOPIC_OVERRIDE, "")?.trim().orEmpty()
        return isValidTopic(override)
    }

    /**
     * Accepts either a bare topic (e.g. {@code hanami-dev-abc12345}) or a full
     * {@code https://ntfy.sh/<topic>} URL. Returns normalized topic or null if invalid.
     */
    fun setTopicOverride(rawInput: String?): String? {
        val normalized = normalizeTopicInput(rawInput) ?: return null
        prefs.edit().putString(KEY_TOPIC_OVERRIDE, normalized).apply()
        return normalized
    }

    fun clearTopicOverride() {
        prefs.edit().remove(KEY_TOPIC_OVERRIDE).apply()
    }

    fun maskedTopic(): String {
        val t = activeTopic()
        return if (t.length <= 10) "****" else "${t.take(6)}…${t.takeLast(4)}"
    }

    fun installIdHash(): String {
        val existing = prefs.getString(KEY_INSTALL_ID, "")?.trim().orEmpty()
        if (existing.length == 12) return existing
        val bytes = ByteArray(6)
        SecureRandom().nextBytes(bytes)
        val generated = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(KEY_INSTALL_ID, generated).apply()
        return generated
    }

    fun rotateInstallId(): String {
        prefs.edit().remove(KEY_INSTALL_ID).apply()
        return installIdHash()
    }

    fun recordPushResult(success: Boolean, statusDetail: String, nowMs: Long = System.currentTimeMillis()) {
        val prevCount = prefs.getInt(KEY_PUSH_COUNT, 0)
        prefs.edit()
            .putLong(KEY_LAST_PUSH_MS, nowMs)
            .putBoolean(KEY_LAST_PUSH_OK, success)
            .putString(KEY_LAST_PUSH_DETAIL, TelemetryPrivacyGuard.sanitizeShort(statusDetail, 120))
            .putInt(KEY_PUSH_COUNT, if (success) prevCount + 1 else prevCount)
            .apply()
    }

    fun lastPushTimestampMs(): Long = prefs.getLong(KEY_LAST_PUSH_MS, 0L)
    fun lastPushSucceeded(): Boolean = prefs.getBoolean(KEY_LAST_PUSH_OK, false)
    fun lastPushDetail(): String = prefs.getString(KEY_LAST_PUSH_DETAIL, "") ?: ""
    fun totalPushedCount(): Int = prefs.getInt(KEY_PUSH_COUNT, 0)

    companion object {
        const val PREFS_NAME = "hanami_telemetry"
        private const val FALLBACK_TOPIC = "hanami-dev-7f3a9c2e8b41d605"
        private const val KEY_TOPIC_OVERRIDE = "ntfy_topic_override"
        private const val KEY_INSTALL_ID = "install_id_hash"
        private const val KEY_LAST_PUSH_MS = "last_push_ms"
        private const val KEY_LAST_PUSH_OK = "last_push_ok"
        private const val KEY_LAST_PUSH_DETAIL = "last_push_detail"
        private const val KEY_PUSH_COUNT = "total_pushed_count"

        private val TOPIC_REGEX = Regex("^[A-Za-z0-9_-]{8,64}$")

        @JvmStatic
        fun isValidTopic(topic: String?): Boolean = topic != null && TOPIC_REGEX.matches(topic)

        @JvmStatic
        fun normalizeTopicInput(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            var candidate = raw.trim()
            val prefixes = listOf("https://ntfy.sh/", "http://ntfy.sh/", "ntfy.sh/")
            for (prefix in prefixes) {
                if (candidate.startsWith(prefix, ignoreCase = true)) {
                    candidate = candidate.substring(prefix.length)
                    break
                }
            }
            val queryIdx = candidate.indexOf('?')
            if (queryIdx >= 0) candidate = candidate.substring(0, queryIdx)
            candidate = candidate.trim('/')
            return if (isValidTopic(candidate)) candidate else null
        }
    }
}
