package com.notcherry.lfm3pocket

import java.util.Locale

/**
 * Opt-in web search backends supported by Hanami.
 * Defaults to [SEARXNG] to preserve existing installations and E2E contracts.
 */
enum class SearchProvider(
    @JvmField val wireName: String,
    @JvmField val displayName: String,
    @JvmField val needsEndpoint: Boolean,
    @JvmField val needsApiKey: Boolean,
    @JvmField val supportsOptionalToken: Boolean,
) {
    SEARXNG("searxng", "SearXNG", true, false, true),
    WIKIPEDIA("wikipedia", "Wikipedia", false, false, false),
    BRAVE("brave", "Brave Search", false, true, false),
    TAVILY("tavily", "Tavily", false, true, false),
    ;

    companion object {
        @JvmStatic
        fun fromWire(raw: String?): SearchProvider {
            val norm = raw?.trim { it <= ' ' }?.lowercase(Locale.ROOT) ?: return SEARXNG
            return entries.firstOrNull { it.wireName == norm } ?: SEARXNG
        }
    }
}
