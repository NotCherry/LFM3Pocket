package com.notcherry.lfm3pocket.telemetry

import android.content.Context
import android.content.SharedPreferences
import java.net.URI

/**
 * Persistent opt-in configuration for Hanami's write-only telemetry relay (ADR 0069).
 *
 * Strictly OFF by default ({@code isOptInEnabled() == false}) in all builds.
 * Never stores a persistent cross-session user or device identifier.
 */
class TelemetryConfigStore(
    private val prefs: SharedPreferences,
    private val defaultRelayUrl: String = TelemetryBuildConfig.DEFAULT_RELAY_URL,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    fun isOptInEnabled(): Boolean = prefs.getBoolean(KEY_OPT_IN_ENABLED, false)

    fun setOptInEnabled(enabled: Boolean, nowMs: Long = System.currentTimeMillis()) {
        val editor = prefs.edit().putBoolean(KEY_OPT_IN_ENABLED, enabled)
        if (enabled) {
            editor.putLong(KEY_CONSENT_TS_MS, nowMs)
        } else {
            editor.remove(KEY_CONSENT_TS_MS)
        }
        editor.apply()
    }

    fun consentTimestampMs(): Long = prefs.getLong(KEY_CONSENT_TS_MS, 0L)

    fun activeRelayUrl(): String {
        val override = prefs.getString(KEY_RELAY_URL_OVERRIDE, "")?.trim().orEmpty()
        if (isValidHttpsRelayUrl(override)) return override
        return if (isValidHttpsRelayUrl(defaultRelayUrl)) defaultRelayUrl else ""
    }

    fun hasCustomRelayUrlOverride(): Boolean {
        val override = prefs.getString(KEY_RELAY_URL_OVERRIDE, "")?.trim().orEmpty()
        return isValidHttpsRelayUrl(override)
    }

    fun setRelayUrlOverride(rawUrl: String?): String? {
        val normalized = normalizeRelayUrl(rawUrl) ?: return null
        prefs.edit().putString(KEY_RELAY_URL_OVERRIDE, normalized).apply()
        return normalized
    }

    fun clearRelayUrlOverride() {
        prefs.edit().remove(KEY_RELAY_URL_OVERRIDE).apply()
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

    /** Persistent cross-restart deduplication to prevent startup crash loops from flooding the outbox. */
    fun shouldAcceptPersistentFingerprint(
        fingerprint: String,
        windowMs: Long = TelemetryOutbox.DEDUPE_WINDOW_MS,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val lastFp = prefs.getString(KEY_LAST_CRASH_FP, "") ?: ""
        val lastTs = prefs.getLong(KEY_LAST_CRASH_FP_MS, 0L)
        if (lastFp == fingerprint && nowMs - lastTs in 0 until windowMs) {
            return false
        }
        prefs.edit()
            .putString(KEY_LAST_CRASH_FP, fingerprint)
            .putLong(KEY_LAST_CRASH_FP_MS, nowMs)
            .commit()
        return true
    }

    companion object {
        const val PREFS_NAME = "hanami_telemetry_optin"
        private const val KEY_OPT_IN_ENABLED = "telemetry_opt_in"
        private const val KEY_CONSENT_TS_MS = "telemetry_consent_ts_ms"
        private const val KEY_RELAY_URL_OVERRIDE = "telemetry_relay_url_override"
        private const val KEY_LAST_PUSH_MS = "last_push_ms"
        private const val KEY_LAST_PUSH_OK = "last_push_ok"
        private const val KEY_LAST_PUSH_DETAIL = "last_push_detail"
        private const val KEY_PUSH_COUNT = "total_pushed_count"
        private const val KEY_LAST_CRASH_FP = "last_crash_fp"
        private const val KEY_LAST_CRASH_FP_MS = "last_crash_fp_ms"

        @JvmStatic
        fun isValidHttpsRelayUrl(url: String?): Boolean = normalizeRelayUrl(url) != null

        @JvmStatic
        fun normalizeRelayUrl(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            if (!trimmed.startsWith("https://", ignoreCase = true)) return null
            return try {
                val uri = URI(trimmed)
                val host = uri.host?.trim().orEmpty()
                if (host.isEmpty() || host.equals("ntfy.sh", ignoreCase = true)) return null
                if (!uri.userInfo.isNullOrEmpty()) return null
                val cleanPath = if (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") "/v1/report" else uri.rawPath
                URI("https", null, host, uri.port, cleanPath, null, null).toString()
            } catch (_: Throwable) {
                null
            }
        }
    }
}
