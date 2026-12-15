package com.notcherry.lfm3pocket

import java.net.URI
import java.util.Locale

/**
 * Opt-in endpoint and credential policy for web search providers.
 *
 * For SearXNG, public hosts strictly require `https://`, while local loopback
 * (`http://127.0.0.1`, `http://localhost`, `http://[::1]`) is allowed
 * for self-hosted Termux / tunnelled instances (matching `network_security_config.xml`).
 */
object SearchEndpointPolicy {
    const val SEARXNG_ENDPOINT_ERROR =
        "Use an HTTPS SearXNG search endpoint (or http://127.0.0.1 for local Termux)."

    @JvmStatic
    fun accepts(endpoint: String?): Boolean {
        val value = endpoint?.trim { it <= ' ' }
        if (value.isNullOrEmpty()) return true
        val uri = parseUri(value)
        val scheme = uri?.scheme?.lowercase(Locale.ROOT) ?: ""
        val host = uri?.host?.lowercase(Locale.ROOT) ?: ""
        return host.isNotEmpty() &&
            (scheme == "https" || (scheme == "http" && McpEndpointPolicy.isLoopback(host)))
    }

    private fun parseUri(value: String): URI? =
        try {
            URI.create(value)
        } catch (_: IllegalArgumentException) {
            null
        }

    @JvmStatic
    fun enabled(requested: Boolean, endpoint: String?): Boolean =
        enabled(requested, SearchProvider.SEARXNG, endpoint, "")

    @JvmStatic
    fun configured(provider: SearchProvider?, endpoint: String?, apiKey: String?): Boolean =
        validationError(provider, endpoint, apiKey) == null

    @JvmStatic
    fun enabled(
        requested: Boolean,
        provider: SearchProvider?,
        endpoint: String?,
        apiKey: String?,
    ): Boolean = requested && configured(provider, endpoint, apiKey)

    @JvmStatic
    fun validationError(provider: SearchProvider?, endpoint: String?, apiKey: String?): String? =
        when (provider ?: SearchProvider.SEARXNG) {
            SearchProvider.SEARXNG -> {
                val value = endpoint?.trim { it <= ' ' } ?: ""
                if (value.isEmpty() || !accepts(value)) SEARXNG_ENDPOINT_ERROR else null
            }
            SearchProvider.WIKIPEDIA -> null
            SearchProvider.BRAVE -> {
                val key = apiKey?.trim { it <= ' ' } ?: ""
                if (key.isEmpty()) "Enter your Brave Search API key." else null
            }
            SearchProvider.TAVILY -> {
                val key = apiKey?.trim { it <= ' ' } ?: ""
                if (key.isEmpty()) "Enter your Tavily API key." else null
            }
        }
}
