package com.notcherry.lfm3pocket

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom
import java.util.Base64
import java.util.Collections
import java.util.LinkedHashSet

/**
 * Model path and background-mode switches. The file name stays `MainActivity`
 * so instrumentation that seeds that file, and the service, share it with chat.
 *
 * Do not switch callers to `Activity.getPreferences`. That API names the
 * file from the install id. The install id is `dev.notcherry.hanami` while
 * the activity class is still in `com.notcherry.lfm3pocket`, so
 * `getPreferences` would open a different file and ignore a seeded model.
 */
class RuntimePreferences(context: Context?) {
    companion object {
        internal const val FILE = "MainActivity"

        /**
         * Mirrors `Activity.getLocalClassName`, which `getPreferences` uses
         * as the file name. When the install id and the class package differ, the file
         * name is the full class name rather than the simple name.
         */
        @JvmStatic
        @JvmName("activityPreferenceName")
        internal fun activityPreferenceName(installPackage: String?, className: String?): String {
            if (installPackage != null && className != null &&
                className.startsWith(installPackage) &&
                className.length > installPackage.length &&
                className[installPackage.length] == '.'
            ) {
                return className.substring(installPackage.length + 1)
            }
            return className ?: ""
        }
    }

    private val prefs: SharedPreferences

    init {
        // attachBaseContext may run before Application is bound; fall back to the base context.
        var store: Context? = null
        try {
            store = context?.applicationContext
        } catch (_: RuntimeException) {
            // Fall through to the base context below.
        }
        if (store == null) store = context
        prefs = (store ?: throw NullPointerException())
            .getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }

    fun raw(): SharedPreferences = prefs

    fun keepLoaded(): Boolean = prefs.getBoolean("keep_loaded", true)

    fun idleMinutes(): Int {
        val value = prefs.getInt("idle_unload_minutes", 0)
        return if (value == 15 || value == 60) value else 0
    }

    fun lockPreview(): Boolean = prefs.getBoolean("lock_screen_preview", false)

    /** Opt-in `127.0.0.1` prompt listener. Off by default; cannot approve tools. */
    fun loopbackEnabled(): Boolean = prefs.getBoolean("loopback_api", false)

    /** Opt-in network tools such as Open-Meteo weather. Off by default. */
    fun networkToolsEnabled(): Boolean = prefs.getBoolean("network_tools", false)

    /** English-only tiny-voca TTS for Speak reply (off by default). */
    fun tinyVocaEnglishTtsEnabled(): Boolean = prefs.getBoolean("tiny_voca_english_tts", false)

    /** Opt-in notification access for summarize-on-request. Default off. */
    fun notificationAccessEnabled(): Boolean =
        prefs.getBoolean("notification_access_enabled", false)

    /** Per-app allowlist for notification access. Empty means deny all. */
    fun notificationAllowlist(): Set<@JvmSuppressWildcards String> {
        val stored: Set<String?>? =
            prefs.getStringSet("notification_allowlist", Collections.emptySet())
        val copy = LinkedHashSet<String>()
        if (stored != null) {
            for (value in stored) {
                if (value != null) {
                    val trimmed = value.trim { it <= ' ' }
                    if (trimmed.isNotEmpty()) copy.add(trimmed)
                }
            }
        }
        return Collections.unmodifiableSet(copy)
    }

    /** Speech input backend. Defaults to the existing LFM3-Omni audio-in path. */
    fun speechInputMode(): SpeechInputMode =
        SpeechInputMode.fromWire(prefs.getString("speech_input_mode", SpeechInputMode.OMNI_AUDIO.wireName))

    /** Local Cactus Whistle model path (.cact) for optional STT. Empty means unconfigured. */
    fun cactusWhistleModelPath(): String = prefs.getString("cactus_whistle_model", "") ?: ""

    /** Local Cactus Mirage model path (.cact) for optional vision perception. Empty means unconfigured. */
    fun cactusMirageModelPath(): String = prefs.getString("cactus_mirage_model", "") ?: ""

    /** Local tstt model path (.tstt) for optional STT. Empty means unconfigured. */
    fun tsttModelPath(): String = prefs.getString("tstt_model_path", "") ?: ""

    /** Selected in-app tstt download variant (defaults to Tiny ~13.9 MB). */
    fun tsttModelVariant(): TsttModelManifest.Variant =
        TsttModelManifest.Variant.fromWire(
            prefs.getString("tstt_model_variant", TsttModelManifest.Variant.TINY.wireName),
        )

    /** Selected recommended LFM3 variant id for one-tap download, or empty if unset. */
    fun recommendedModelVariantId(): String =
        prefs.getString("recommended_model_variant_id", "") ?: ""

    /** Optional speculative draft GGUF path (DSpark / DFlash / Draft-Simple). Empty means disabled. */
    fun draftModelPath(): String = prefs.getString("draft_model_path", "") ?: ""

    /** Display filename for the configured speculative draft GGUF. */
    fun draftModelName(): String = prefs.getString("draft_model_name", "") ?: ""

    /** Selected curated draft preset id queued for background download, or empty if unset. */
    fun pendingDraftPresetId(): String = prefs.getString("pending_draft_preset_id", "") ?: ""

    /** Target calendar for write tools; empty means no calendar picked (writes blocked). */
    fun calendarWriteId(): String = prefs.getString("calendar_write_id", "") ?: ""

    /** Optional human-readable label for the picked calendar (Settings display only). */
    fun calendarWriteLabel(): String = prefs.getString("calendar_write_label", "") ?: ""

    /** Persisted SAF tree URI for the offline Local Workspace folder; empty means unmounted. */
    fun workspaceTreeUri(): String = prefs.getString("workspace_tree_uri", "") ?: ""

    /** Human-readable display label for the mounted Local Workspace folder. */
    fun workspaceLabel(): String = prefs.getString("workspace_label", "") ?: ""

    /**
     * App-level interface size multiplier (0.80–1.30). Applied via densityDpi so typography and
     * spacing scale together on top of the system font scale. Default is [InterfaceSize.DEFAULT].
     */
    fun interfaceScale(): Float {
        val stored = prefs.getFloat("interface_scale", InterfaceSize.DEFAULT)
        return InterfaceSize.clamp(stored)
    }

    fun setInterfaceScale(value: Float) {
        prefs.edit().putFloat("interface_scale", InterfaceSize.clamp(value)).apply()
    }

    fun setKeepLoaded(value: Boolean) {
        prefs.edit().putBoolean("keep_loaded", value).apply()
    }

    fun setIdleMinutes(value: Int) {
        val stored = if (value == 15 || value == 60) value else 0
        prefs.edit().putInt("idle_unload_minutes", stored).apply()
    }

    fun setLockPreview(value: Boolean) {
        prefs.edit().putBoolean("lock_screen_preview", value).apply()
    }

    fun setLoopbackEnabled(value: Boolean) {
        prefs.edit().putBoolean("loopback_api", value).apply()
    }

    fun setNetworkToolsEnabled(value: Boolean) {
        prefs.edit().putBoolean("network_tools", value).apply()
    }

    fun setTinyVocaEnglishTtsEnabled(value: Boolean) {
        prefs.edit().putBoolean("tiny_voca_english_tts", value).apply()
    }

    fun setNotificationAccessEnabled(value: Boolean) {
        prefs.edit().putBoolean("notification_access_enabled", value).apply()
    }

    fun setNotificationAllowlist(packages: Set<@JvmSuppressWildcards String?>?) {
        val copy = LinkedHashSet<String>()
        if (packages != null) {
            for (value in packages) {
                if (value == null) continue
                val trimmed = value.trim { it <= ' ' }
                if (trimmed.isNotEmpty()) copy.add(trimmed)
            }
        }
        prefs.edit().putStringSet("notification_allowlist", copy).apply()
    }

    fun setSpeechInputMode(mode: SpeechInputMode?) {
        val value = mode ?: SpeechInputMode.OMNI_AUDIO
        prefs.edit().putString("speech_input_mode", value.wireName).apply()
    }

    fun setCactusWhistleModelPath(path: String?) {
        prefs.edit().putString("cactus_whistle_model", path?.trim { it <= ' ' } ?: "").apply()
    }

    fun setCactusMirageModelPath(path: String?) {
        prefs.edit().putString("cactus_mirage_model", path?.trim { it <= ' ' } ?: "").apply()
    }

    fun setTsttModelPath(path: String?) {
        prefs.edit().putString("tstt_model_path", path?.trim { it <= ' ' } ?: "").apply()
    }

    fun setTsttModelVariant(variant: TsttModelManifest.Variant?) {
        val value = variant ?: TsttModelManifest.Variant.TINY
        prefs.edit().putString("tstt_model_variant", value.wireName).apply()
    }

    fun setRecommendedModelVariantId(variantId: String?) {
        prefs.edit().putString("recommended_model_variant_id", variantId?.trim() ?: "").apply()
    }

    fun setDraftModel(path: String?, name: String?) {
        prefs.edit()
            .putString("draft_model_path", path?.trim { it <= ' ' } ?: "")
            .putString("draft_model_name", name?.trim { it <= ' ' } ?: "")
            .apply()
    }

    fun clearDraftModel() {
        prefs.edit().remove("draft_model_path").remove("draft_model_name").apply()
    }

    fun setPendingDraftPresetId(id: String?) {
        prefs.edit().putString("pending_draft_preset_id", id?.trim() ?: "").apply()
    }

    fun setCalendarWriteTarget(id: String?, label: String?) {
        prefs.edit()
            .putString("calendar_write_id", id ?: "")
            .putString("calendar_write_label", label ?: "")
            .apply()
    }

    fun setWorkspaceTarget(treeUri: String?, label: String?) {
        prefs.edit()
            .putString("workspace_tree_uri", treeUri?.trim { it <= ' ' } ?: "")
            .putString("workspace_label", label?.trim { it <= ' ' } ?: "")
            .apply()
    }

    /** Serialized JSON array of user-defined offline local Intent/URI shortcuts. */
    fun customShortcutsJson(): String = prefs.getString("custom_shortcuts_json", "[]") ?: "[]"

    fun setCustomShortcutsJson(json: String?) {
        prefs.edit().putString("custom_shortcuts_json", json ?: "[]").apply()
    }

    /** Serialized JSON array of configured MCP Streamable HTTP servers and cached tool lists. */
    fun mcpServersJson(): String = prefs.getString("mcp_servers_json", "[]") ?: "[]"

    fun setMcpServersJson(json: String?) {
        prefs.edit().putString("mcp_servers_json", json ?: "[]").apply()
    }

    /** Serialized Reflex Compiler traces + policies (on-device only). */
    fun reflexJson(): String = prefs.getString("reflex_compiler_json", "") ?: ""

    fun setReflexJson(json: String?) {
        prefs.edit().putString("reflex_compiler_json", json ?: "").apply()
    }

    /** Per-install secret required by the opt-in localhost prompt API. Never logged. */
    @Synchronized
    fun loopbackToken(): String {
        val token = prefs.getString("loopback_token", "")
        if (!token.isNullOrEmpty()) return token
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        val generated = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        prefs.edit().putString("loopback_token", generated).apply()
        return generated
    }
}
