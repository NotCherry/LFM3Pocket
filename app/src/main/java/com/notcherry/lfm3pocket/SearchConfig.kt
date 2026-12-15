package com.notcherry.lfm3pocket

import android.content.SharedPreferences

/** Immutable snapshot of the user's opt-in web search configuration. */
class SearchConfig(
    provider: SearchProvider?,
    endpoint: String?,
    apiKey: String?,
    @JvmField val enabled: Boolean,
) {
    @JvmField
    val provider: SearchProvider = provider ?: SearchProvider.SEARXNG

    @JvmField
    val endpoint: String = endpoint?.trim { it <= ' ' } ?: ""

    @JvmField
    val apiKey: String = apiKey?.trim { it <= ' ' } ?: ""

    fun isConfigured(): Boolean = SearchEndpointPolicy.configured(provider, endpoint, apiKey)

    fun isReady(): Boolean = SearchEndpointPolicy.enabled(enabled, provider, endpoint, apiKey)

    companion object {
        const val PREF_PROVIDER = "search_provider"
        const val PREF_ENDPOINT = "search_endpoint"
        const val PREF_API_KEY = "search_api_key"
        const val PREF_ENABLED = "search_enabled"

        @JvmStatic
        fun forSearxng(endpoint: String?, enabled: Boolean): SearchConfig =
            SearchConfig(SearchProvider.SEARXNG, endpoint, "", enabled)

        @JvmStatic
        fun apiKeyPrefFor(provider: SearchProvider?): String {
            val p = provider ?: SearchProvider.SEARXNG
            return "${PREF_API_KEY}_${p.wireName}"
        }

        @JvmStatic
        fun readApiKey(prefs: SharedPreferences?, provider: SearchProvider?): String {
            val p = provider ?: SearchProvider.SEARXNG
            if (prefs == null || (!p.needsApiKey && !p.supportsOptionalToken)) return ""
            val scoped = prefs.getString(apiKeyPrefFor(p), null)
            val active = SearchProvider.fromWire(
                prefs.getString(PREF_PROVIDER, SearchProvider.SEARXNG.wireName),
            )
            return when {
                scoped != null -> scoped.trim { it <= ' ' }
                active == p -> prefs.getString(PREF_API_KEY, "")?.trim { it <= ' ' } ?: ""
                else -> ""
            }
        }

        @JvmStatic
        fun fromPreferences(prefs: SharedPreferences?): SearchConfig {
            if (prefs == null) return SearchConfig(SearchProvider.SEARXNG, "", "", false)
            val provider = SearchProvider.fromWire(
                prefs.getString(PREF_PROVIDER, SearchProvider.SEARXNG.wireName),
            )
            val endpoint = prefs.getString(PREF_ENDPOINT, "")
            val apiKey = readApiKey(prefs, provider)
            val enabled = prefs.getBoolean(PREF_ENABLED, false)
            return SearchConfig(provider, endpoint, apiKey, enabled)
        }

        @JvmStatic
        fun saveToPreferences(prefs: SharedPreferences?, config: SearchConfig?) {
            if (prefs == null || config == null) return
            val editor = prefs.edit()
                .putString(PREF_PROVIDER, config.provider.wireName)
                .putString(PREF_ENDPOINT, config.endpoint)
                .putBoolean(PREF_ENABLED, config.enabled)
            if (config.provider.needsApiKey || config.provider.supportsOptionalToken) {
                editor.putString(PREF_API_KEY, config.apiKey)
                    .putString(apiKeyPrefFor(config.provider), config.apiKey)
            }
            editor.apply()
        }
    }
}
