package com.notcherry.lfm3pocket

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONObject

/**
 * Opt-in web search client supporting SearXNG, Wikipedia, Brave Search API, and Tavily Search API.
 * Network access is only used when the user explicitly configures and enables web search.
 */
@Suppress("TooManyFunctions") // Mechanical conversion; preserves Java surface.
internal object WebSearch {
    private val ACTIVE_CONNECTIONS: MutableSet<HttpURLConnection> =
        Collections.newSetFromMap(ConcurrentHashMap<HttpURLConnection, Boolean>())
    private const val MAX_RESULTS = 5
    private const val MAX_RESPONSE_CHARS = 2_000_000
    private val HTML_TAG_PATTERN: Pattern = Pattern.compile("<[^>]+>")
    private val WHITESPACE_PATTERN: Pattern = Pattern.compile("\\s+")

    const val BRAVE_SEARCH_URL = "https://api.search.brave.com/res/v1/web/search"
    const val TAVILY_SEARCH_URL = "https://api.tavily.com/search"

    class Source(
        @JvmField val title: String?,
        @JvmField val snippet: String?,
        @JvmField val url: String?,
    )

    const val USER_AGENT =
        "Hanami/1.0 (https://github.com/NotCherry/LFM3Pocket; Android on-device assistant)"

    /** Best-effort abort for in-flight search sockets when the user taps Stop or Clear. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // Java best-effort disconnect.
    @JvmStatic
    fun cancelActive() {
        for (connection in ACTIVE_CONNECTIONS) {
            try {
                connection.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Normalizes a user-entered SearXNG URL so bare hosts like `https://searx.example`
     * resolve to `https://searx.example/search`. Preserves explicit paths and query strings.
     */
    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    @JvmStatic
    fun normalizeEndpoint(endpoint: String?): String {
        if (endpoint == null) return ""
        val trimmed = endpoint.trim { it <= ' ' }
        if (trimmed.isEmpty()) return ""
        if (trimmed.contains("?")) return trimmed
        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx < 0) return trimmed
        val pathStart = trimmed.indexOf('/', schemeIdx + 3)
        if (pathStart < 0) return trimmed + "/search"
        val path = trimmed.substring(pathStart)
        if (path == "/") return trimmed + "search"
        return trimmed
    }

    @Throws(Exception::class)
    @JvmStatic
    fun search(endpoint: String?, query: String?): List<Source> = search(endpoint, query, "")

    @Throws(Exception::class)
    @JvmStatic
    fun search(endpoint: String?, query: String?, timeRange: String?): List<Source> =
        search(SearchConfig.forSearxng(endpoint, true), query, timeRange, Locale.getDefault())

    @Throws(Exception::class)
    @JvmStatic
    fun search(config: SearchConfig?, query: String?, timeRange: String?): List<Source> =
        search(config, query, timeRange, Locale.getDefault())

    @Suppress("TooGenericExceptionThrown") // Mechanical conversion; preserves Java exception.
    @Throws(Exception::class)
    @JvmStatic
    fun search(
        config: SearchConfig?,
        query: String?,
        timeRange: String?,
        locale: Locale?,
    ): List<Source> {
        val cfg = config ?: SearchConfig(SearchProvider.SEARXNG, "", "", false)
        val validationError =
            SearchEndpointPolicy.validationError(cfg.provider, cfg.endpoint, cfg.apiKey)
        if (validationError != null) {
            throw Exception(validationError)
        }
        val safeQuery = query?.trim { it <= ' ' } ?: ""
        val safeTimeRange = timeRange?.trim { it <= ' ' } ?: ""
        val effectiveLocale = locale ?: Locale.getDefault()
        return when (cfg.provider) {
            SearchProvider.SEARXNG ->
                searchSearxng(cfg.endpoint, cfg.apiKey, safeQuery, safeTimeRange, effectiveLocale)
            SearchProvider.WIKIPEDIA -> searchWikipedia(safeQuery, effectiveLocale)
            SearchProvider.BRAVE ->
                searchBrave(BRAVE_SEARCH_URL, cfg.apiKey, safeQuery, safeTimeRange, effectiveLocale)
            SearchProvider.TAVILY ->
                searchTavily(TAVILY_SEARCH_URL, cfg.apiKey, safeQuery, safeTimeRange,
                    effectiveLocale)
            else -> throw Exception("Unsupported search provider.")
        }
    }

    @Suppress("TooGenericExceptionThrown") // Mechanical conversion; preserves Java exception.
    @Throws(Exception::class)
    @JvmStatic
    fun searchSearxng(
        endpoint: String?,
        bearerToken: String?,
        query: String?,
        timeRange: String?,
        locale: Locale?,
    ): List<Source> {
        val normalized = normalizeEndpoint(endpoint)
        if (!SearchEndpointPolicy.accepts(normalized) || normalized.isEmpty()) {
            throw Exception(SearchEndpointPolicy.SEARXNG_ENDPOINT_ERROR)
        }
        val separator = if (normalized.contains("?")) "&" else "?"
        val urlBuilder = StringBuilder(normalized)
            .append(separator)
            .append("q=")
            .append(URLEncoder.encode(query ?: "", StandardCharsets.UTF_8.name()))
            .append("&format=json")
        if (timeRange != null && timeRange.trim { it <= ' ' }.isNotEmpty()) {
            urlBuilder.append("&time_range=").append(
                URLEncoder.encode(timeRange.trim { it <= ' ' }, StandardCharsets.UTF_8.name()),
            )
        }
        val auth = if (bearerToken == null || bearerToken.trim { it <= ' ' }.isEmpty()) {
            null
        } else {
            "Bearer " + bearerToken.trim { it <= ' ' }
        }
        val raw = executeRequest(urlBuilder.toString(), "GET", null, auth, null, locale,
            SearchProvider.SEARXNG)
        return parseSearxngJson(raw)
    }

    @Throws(Exception::class)
    @JvmStatic
    fun searchWikipedia(query: String?, locale: Locale?): List<Source> {
        val lang = wikipediaLanguage(locale)
        val primaryUrl = "https://" + lang + ".wikipedia.org/w/api.php"
        val results = searchWikipediaAt(primaryUrl, lang, query, locale)
        if (results.isEmpty() && lang != "en") {
            return searchWikipediaAt("https://en.wikipedia.org/w/api.php", "en", query, locale)
        }
        return results
    }

    @Suppress("ThrowingExceptionsWithoutMessageOrCause") // Preserves Java NPE on null apiUrl.
    @Throws(Exception::class)
    @JvmStatic
    fun searchWikipediaAt(
        apiUrl: String?,
        lang: String?,
        query: String?,
        locale: Locale?,
    ): List<Source> {
        val base = apiUrl ?: throw NullPointerException()
        val separator = if (base.contains("?")) "&" else "?"
        val url = base + separator +
            "action=query&list=search&srsearch=" +
            URLEncoder.encode(query ?: "", StandardCharsets.UTF_8.name()) +
            "&srlimit=" + MAX_RESULTS +
            "&utf8=1&format=json"
        val raw = executeRequest(url, "GET", null, null, null, locale, SearchProvider.WIKIPEDIA)
        return parseWikipediaJson(raw, lang)
    }

    @Suppress(
        "TooGenericExceptionThrown",
        "ThrowingExceptionsWithoutMessageOrCause",
    ) // Mechanical conversion; preserves Java exception and NPE on null baseUrl.
    @Throws(Exception::class)
    @JvmStatic
    fun searchBrave(
        baseUrl: String?,
        apiKey: String?,
        query: String?,
        timeRange: String?,
        locale: Locale?,
    ): List<Source> {
        if (apiKey == null || apiKey.trim { it <= ' ' }.isEmpty()) {
            throw Exception("Enter your Brave Search API key.")
        }
        val base = baseUrl ?: throw NullPointerException()
        val separator = if (base.contains("?")) "&" else "?"
        val urlBuilder = StringBuilder(base)
            .append(separator)
            .append("q=")
            .append(URLEncoder.encode(query ?: "", StandardCharsets.UTF_8.name()))
            .append("&count=")
            .append(MAX_RESULTS)
        val freshness = mapBraveFreshness(timeRange)
        if (freshness != null) {
            urlBuilder.append("&freshness=").append(freshness)
        }
        val raw = executeRequest(urlBuilder.toString(), "GET", null, null,
            apiKey.trim { it <= ' ' }, locale, SearchProvider.BRAVE)
        return parseBraveJson(raw)
    }

    @Suppress("TooGenericExceptionThrown") // Mechanical conversion; preserves Java exception.
    @Throws(Exception::class)
    @JvmStatic
    fun searchTavily(
        baseUrl: String?,
        apiKey: String?,
        query: String?,
        timeRange: String?,
        locale: Locale?,
    ): List<Source> {
        if (apiKey == null || apiKey.trim { it <= ' ' }.isEmpty()) {
            throw Exception("Enter your Tavily API key.")
        }
        val payload = JSONObject()
        payload.put("query", query ?: "")
        payload.put("max_results", MAX_RESULTS)
        payload.put("search_depth", "basic")
        val normalizedRange = normalizeTavilyTimeRange(timeRange)
        if (normalizedRange != null) {
            payload.put("time_range", normalizedRange)
        }
        val raw = executeRequest(baseUrl, "POST", payload.toString(),
            "Bearer " + apiKey.trim { it <= ' ' }, null, locale, SearchProvider.TAVILY)
        return parseTavilyJson(raw)
    }

    @Suppress(
        "LongMethod",
        "LongParameterList",
        "TooGenericExceptionThrown",
        "ThrowsCount",
        "UnsafeCast",
    ) // Mechanical conversion; preserves Java signature, exceptions and cast.
    @Throws(Exception::class)
    private fun executeRequest(
        requestUrl: String?,
        method: String,
        jsonBody: String?,
        authorizationHeader: String?,
        braveTokenHeader: String?,
        locale: Locale?,
        provider: SearchProvider,
    ): String {
        val connection = URL(requestUrl).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 8000
        connection.readTimeout = 10000
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Accept-Language", buildAcceptLanguageHeader(locale))
        connection.setRequestProperty("User-Agent", USER_AGENT)
        if (authorizationHeader != null && authorizationHeader.isNotEmpty()) {
            connection.setRequestProperty("Authorization", authorizationHeader)
        }
        if (braveTokenHeader != null && braveTokenHeader.isNotEmpty()) {
            connection.setRequestProperty("X-Subscription-Token", braveTokenHeader)
        }
        ACTIVE_CONNECTIONS.add(connection)
        try {
            if (jsonBody != null) {
                val bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setFixedLengthStreamingMode(bodyBytes.size)
                connection.outputStream.use { out ->
                    out.write(bodyBytes)
                }
            }
            val code = connection.responseCode
            if (code < 200 || code >= 300) {
                val retryAfter = connection.getHeaderField("Retry-After")
                throw Exception(formatHttpError(provider, code, retryAfter))
            }
            return connection.inputStream.use { input ->
                BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { reader ->
                    val body = StringBuilder()
                    val buffer = CharArray(4096)
                    var n = reader.read(buffer)
                    while (n != -1) {
                        if (body.length + n > MAX_RESPONSE_CHARS) {
                            throw Exception("Search response is too large")
                        }
                        body.append(buffer, 0, n)
                        n = reader.read(buffer)
                    }
                    val raw = body.toString().trim { it <= ' ' }
                    if (raw.startsWith("<")) {
                        throw Exception(
                            "Search endpoint returned HTML instead of JSON " +
                                "(check /search path and format=json)",
                        )
                    }
                    raw
                }
            }
        } finally {
            ACTIVE_CONNECTIONS.remove(connection)
            connection.disconnect()
        }
    }

    @Suppress("CyclomaticComplexMethod", "ReturnCount") // Mechanical conversion; Java branches.
    @JvmStatic
    fun formatHttpError(provider: SearchProvider?, code: Int, retryAfter: String?): String {
        var retrySuffix = ""
        if (retryAfter != null && retryAfter.trim { it <= ' ' }.isNotEmpty()) {
            retrySuffix = "; Retry-After: " + retryAfter.trim { it <= ' ' }
        }
        val active = provider ?: SearchProvider.SEARXNG
        return when (active) {
            SearchProvider.SEARXNG -> when (code) {
                401 -> "SearXNG returned HTTP 401 (authentication required — " +
                    "add a Bearer token in Settings)"
                403 -> "SearXNG returned HTTP 403 (JSON format disabled on this instance — " +
                    "enable formats: [html, json] or switch provider in Settings)"
                429 -> "SearXNG returned HTTP 429 (rate limited" + retrySuffix +
                    "). Public SearXNG instances block JSON API clients — use a self-hosted " +
                    "instance (limiter: false or pass_ip) or switch to Wikipedia, Brave Search, " +
                    "or Tavily in Settings."
                else -> "SearXNG returned HTTP " + code
            }
            SearchProvider.BRAVE -> when {
                code == 401 || code == 403 ->
                    "Brave Search returned HTTP " + code +
                        " (check your Brave Search API key in Settings)"
                code == 429 ->
                    "Brave Search returned HTTP 429 (rate limit or monthly quota reached" +
                        retrySuffix + ")"
                else -> "Brave Search returned HTTP " + code
            }
            SearchProvider.TAVILY -> when {
                code == 401 || code == 403 ->
                    "Tavily returned HTTP " + code +
                        " (check your Tavily API key in Settings)"
                code == 429 || code == 432 ->
                    "Tavily returned HTTP " + code +
                        " (rate limit or monthly quota reached" + retrySuffix + ")"
                else -> "Tavily returned HTTP " + code
            }
            SearchProvider.WIKIPEDIA -> when (code) {
                429 -> "Wikipedia returned HTTP 429 (rate limited" + retrySuffix + ")"
                else -> "Wikipedia returned HTTP " + code
            }
            else -> "Search returned HTTP " + code
        }
    }

    @Suppress("LoopWithTooManyJumpStatements") // Mechanical conversion; preserves Java loop.
    @Throws(Exception::class)
    @JvmStatic
    fun parseSearxngJson(raw: String?): List<Source> {
        val results: JSONArray? = JSONObject(raw).optJSONArray("results")
        val sources = ArrayList<Source>()
        if (results == null) return sources
        var i = 0
        while (i < results.length() && sources.size < MAX_RESULTS) {
            val item = results.optJSONObject(i)
            i++
            if (item == null) continue
            val resultUrl = item.optString("url", "")
            if (!isHttpUrl(resultUrl)) continue
            sources.add(Source(item.optString("title", "Web result"),
                item.optString("content", ""), resultUrl))
        }
        return sources
    }

    @Suppress("LoopWithTooManyJumpStatements") // Mechanical conversion; preserves Java loop.
    @Throws(Exception::class)
    @JvmStatic
    fun parseWikipediaJson(raw: String?, lang: String?): List<Source> {
        val safeLang = sanitizeWikiLang(lang)
        val root = JSONObject(raw)
        val queryObj = root.optJSONObject("query")
        val results: JSONArray? = queryObj?.optJSONArray("search")
        val sources = ArrayList<Source>()
        if (results == null) return sources
        var i = 0
        while (i < results.length() && sources.size < MAX_RESULTS) {
            val item = results.optJSONObject(i)
            i++
            if (item == null) continue
            val title = item.optString("title", "").trim { it <= ' ' }
            if (title.isEmpty()) continue
            val pageId = item.optLong("pageid", 0L)
            val resultUrl = if (pageId > 0L) {
                "https://" + safeLang + ".wikipedia.org/?curid=" + pageId
            } else {
                "https://" + safeLang + ".wikipedia.org/wiki/" +
                    URLEncoder.encode(title.replace(' ', '_'), StandardCharsets.UTF_8.name())
            }
            val snippet = stripHtml(item.optString("snippet", ""))
            sources.add(Source(title, snippet, resultUrl))
        }
        return sources
    }

    @Suppress("LoopWithTooManyJumpStatements") // Mechanical conversion; preserves Java loop.
    @Throws(Exception::class)
    @JvmStatic
    fun parseBraveJson(raw: String?): List<Source> {
        val root = JSONObject(raw)
        val web = root.optJSONObject("web")
        val results: JSONArray? = web?.optJSONArray("results")
        val sources = ArrayList<Source>()
        if (results == null) return sources
        var i = 0
        while (i < results.length() && sources.size < MAX_RESULTS) {
            val item = results.optJSONObject(i)
            i++
            if (item == null) continue
            val resultUrl = item.optString("url", "")
            if (!isHttpUrl(resultUrl)) continue
            var snippet = stripHtml(item.optString("description", ""))
            if (snippet.isEmpty()) {
                val extras = item.optJSONArray("extra_snippets")
                if (extras != null && extras.length() > 0) {
                    snippet = stripHtml(extras.optString(0, ""))
                }
            }
            sources.add(Source(stripHtml(item.optString("title", "Web result")),
                snippet, resultUrl))
        }
        return sources
    }

    @Suppress("LoopWithTooManyJumpStatements") // Mechanical conversion; preserves Java loop.
    @Throws(Exception::class)
    @JvmStatic
    fun parseTavilyJson(raw: String?): List<Source> {
        val results: JSONArray? = JSONObject(raw).optJSONArray("results")
        val sources = ArrayList<Source>()
        if (results == null) return sources
        var i = 0
        while (i < results.length() && sources.size < MAX_RESULTS) {
            val item = results.optJSONObject(i)
            i++
            if (item == null) continue
            val resultUrl = item.optString("url", "")
            if (!isHttpUrl(resultUrl)) continue
            sources.add(Source(item.optString("title", "Web result"),
                item.optString("content", ""), resultUrl))
        }
        return sources
    }

    @JvmStatic
    fun buildAcceptLanguageHeader(locale: Locale?): String {
        val effective = locale ?: Locale.US
        val lang: String? = effective.language
        if (lang == null || lang.trim { it <= ' ' }.isEmpty()) {
            return "en-US,en;q=0.9"
        }
        val normLang = lang.trim { it <= ' ' }.lowercase(Locale.ROOT)
        val country: String? = effective.country
        val normCountry = country?.trim { it <= ' ' }?.uppercase(Locale.ROOT) ?: ""
        val header = StringBuilder()
        if (normCountry.isNotEmpty()) {
            header.append(normLang).append('-').append(normCountry)
                .append(',').append(normLang).append(";q=0.9")
        } else {
            header.append(normLang)
        }
        if (normLang != "en") {
            header.append(",en;q=0.5")
        }
        return header.toString()
    }

    @JvmStatic
    fun wikipediaLanguage(locale: Locale?): String {
        if (locale == null) return "en"
        return sanitizeWikiLang(locale.language)
    }

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    private fun sanitizeWikiLang(raw: String?): String {
        if (raw == null) return "en"
        val lang = raw.trim { it <= ' ' }.lowercase(Locale.ROOT)
        if (lang.length < 2 || lang.length > 3) return "en"
        for (i in lang.indices) {
            val c = lang[i]
            if (c < 'a' || c > 'z') return "en"
        }
        return lang
    }

    @JvmStatic
    fun mapBraveFreshness(timeRange: String?): String? {
        if (timeRange == null) return null
        return when (timeRange.trim { it <= ' ' }.lowercase(Locale.ROOT)) {
            "day", "pd" -> "pd"
            "week", "pw" -> "pw"
            "month", "pm" -> "pm"
            "year", "py" -> "py"
            else -> null
        }
    }

    @JvmStatic
    fun normalizeTavilyTimeRange(timeRange: String?): String? {
        if (timeRange == null) return null
        return when (timeRange.trim { it <= ' ' }.lowercase(Locale.ROOT)) {
            "day", "week", "month", "year" ->
                timeRange.trim { it <= ' ' }.lowercase(Locale.ROOT)
            else -> null
        }
    }

    @JvmStatic
    fun stripHtml(raw: String?): String {
        if (raw == null || raw.isEmpty()) return ""
        val noTags = HTML_TAG_PATTERN.matcher(raw).replaceAll("")
        val unescaped = noTags
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
        return WHITESPACE_PATTERN.matcher(unescaped).replaceAll(" ").trim { it <= ' ' }
    }

    private fun isHttpUrl(url: String?): Boolean =
        url != null && (url.startsWith("https://") || url.startsWith("http://"))
}
