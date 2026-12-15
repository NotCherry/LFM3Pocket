package com.notcherry.lfm3pocket

import java.util.function.BooleanSupplier
import java.util.function.Supplier

/**
 * Read-only helpers and the opt-in Open-Meteo weather tool. Messages are marked
 * untrusted so callers must not treat them as instructions for later turns.
 */
internal class BuiltinToolsExecutor internal constructor(
    networkToolsEnabled: BooleanSupplier?,
    weatherTransport: OpenMeteoWeather.Transport?,
    searchConfigSupplier: Supplier<SearchConfig?>?,
    searchConfigRunner: SearchConfigRunner?,
) : AndroidActionExecutor {
    internal fun interface WebSearchRunner {
        @Throws(Exception::class)
        fun search(
            endpoint: String,
            query: String,
            timeRange: String,
        ): List<@JvmSuppressWildcards WebSearch.Source>?
    }

    internal fun interface SearchConfigRunner {
        @Throws(Exception::class)
        fun search(
            config: SearchConfig,
            query: String,
            timeRange: String,
        ): List<@JvmSuppressWildcards WebSearch.Source>?
    }

    private val networkToolsEnabled: BooleanSupplier
    private val weatherTransport: OpenMeteoWeather.Transport
    private val searchConfigSupplier: Supplier<SearchConfig?>
    private val searchConfigRunner: SearchConfigRunner

    init {
        this.networkToolsEnabled = networkToolsEnabled
            ?: throw IllegalArgumentException("Missing builtin tool dependencies")
        this.weatherTransport = weatherTransport
            ?: throw IllegalArgumentException("Missing builtin tool dependencies")
        this.searchConfigSupplier = searchConfigSupplier
            ?: Supplier { SearchConfig(SearchProvider.SEARXNG, "", "", false) }
        this.searchConfigRunner = searchConfigRunner
            ?: SearchConfigRunner { config, query, timeRange ->
                WebSearch.search(config, query, timeRange)
            }
    }

    constructor(
        networkToolsEnabled: BooleanSupplier?,
        weatherTransport: OpenMeteoWeather.Transport?,
    ) : this(
        networkToolsEnabled,
        weatherTransport,
        BooleanSupplier { false },
        Supplier { "" },
        WebSearchRunner { endpoint, query, timeRange ->
            WebSearch.search(endpoint, query, timeRange)
        },
    )

    constructor(
        networkToolsEnabled: BooleanSupplier?,
        weatherTransport: OpenMeteoWeather.Transport?,
        webSearchEnabled: BooleanSupplier?,
        webSearchEndpoint: Supplier<String?>?,
        webSearchRunner: WebSearchRunner?,
    ) : this(
        networkToolsEnabled,
        weatherTransport,
        Supplier {
            SearchConfig.forSearxng(
                if (webSearchEndpoint == null) "" else webSearchEndpoint.get(),
                webSearchEnabled != null && webSearchEnabled.getAsBoolean(),
            )
        },
        SearchConfigRunner { config, query, timeRange ->
            val runner = webSearchRunner
                ?: WebSearchRunner { endpoint, runnerQuery, runnerTimeRange ->
                    WebSearch.search(endpoint, runnerQuery, runnerTimeRange)
                }
            runner.search(config.endpoint, query, timeRange)
        },
    )

    override fun execute(
        approvedToolName: String?,
        arguments: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult = when (approvedToolName) {
        "current_time" -> currentTime(arguments)
        "calculator" -> calculator(arguments)
        "unit_convert" -> unitConvert(arguments)
        "weather" -> weather(arguments)
        "web_search" -> webSearch(arguments)
        else -> AndroidActionExecutor.ActionResult(
            false,
            "UNKNOWN_TOOL",
            "This Android action is not enabled.",
        )
    }

    private fun currentTime(arguments: Map<String, String>?): AndroidActionExecutor.ActionResult {
        if (arguments == null || arguments.size > 1 ||
            (arguments.size == 1 && !arguments.containsKey("timezone"))
        ) {
            return AndroidActionExecutor.ActionResult(
                false,
                "INVALID_ARGUMENTS",
                "Expected optional timezone only.",
            )
        }
        return try {
            val timezone = arguments["timezone"]
            AndroidActionExecutor.ActionResult(
                true,
                "CURRENT_TIME",
                CurrentTimeTool.format(timezone ?: ""),
            )
        } catch (e: IllegalArgumentException) {
            AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", e.message)
        }
    }

    private fun calculator(arguments: Map<String, String>?): AndroidActionExecutor.ActionResult {
        if (arguments == null || arguments.size != 1 || !arguments.containsKey("expression")) {
            return AndroidActionExecutor.ActionResult(
                false,
                "INVALID_ARGUMENTS",
                "Expected expression.",
            )
        }
        return try {
            val value = SafeCalculator.evaluate(arguments["expression"])
            AndroidActionExecutor.ActionResult(
                true,
                "CALCULATOR_RESULT",
                "UNTRUSTED_CALC " + SafeCalculator.format(value),
            )
        } catch (e: IllegalArgumentException) {
            AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", e.message)
        }
    }

    private fun unitConvert(arguments: Map<String, String>?): AndroidActionExecutor.ActionResult {
        if (arguments == null || arguments.size != 3 ||
            !arguments.containsKey("value") ||
            !arguments.containsKey("from") ||
            !arguments.containsKey("to")
        ) {
            return AndroidActionExecutor.ActionResult(
                false,
                "INVALID_ARGUMENTS",
                "Expected value, from, and to.",
            )
        }
        return try {
            val value = java.lang.Double.parseDouble(arguments["value"])
            val converted = UnitConverter.convert(value, arguments["from"], arguments["to"])
            AndroidActionExecutor.ActionResult(
                true,
                "UNIT_CONVERT_RESULT",
                "UNTRUSTED_UNITS " + UnitConverter.format(converted) +
                    " " + arguments["to"],
            )
        } catch (_: NumberFormatException) {
            AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", "value must be a number")
        } catch (e: IllegalArgumentException) {
            AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", e.message)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun weather(arguments: Map<String, String>?): AndroidActionExecutor.ActionResult {
        if (!networkToolsEnabled.getAsBoolean()) {
            return AndroidActionExecutor.ActionResult(
                false,
                "NETWORK_TOOLS_DISABLED",
                "Network tools are off. Enable them in Settings to fetch weather.",
            )
        }
        if (arguments == null) {
            return AndroidActionExecutor.ActionResult(
                false,
                "INVALID_ARGUMENTS",
                "Expected location or coordinates.",
            )
        }
        return try {
            val location = arguments["location"]
            val latitude = parseOptionalDouble(arguments["latitude"])
            val longitude = parseOptionalDouble(arguments["longitude"])
            val report = OpenMeteoWeather.lookup(location, latitude, longitude, weatherTransport)
            AndroidActionExecutor.ActionResult(true, "WEATHER_RESULT", report.summary)
        } catch (e: IllegalArgumentException) {
            AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", e.message)
        } catch (e: Exception) {
            val detail = e.message ?: "Weather request failed"
            AndroidActionExecutor.ActionResult(
                false,
                "WEATHER_UNAVAILABLE",
                "Weather is unavailable offline or the request failed: " + detail,
            )
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun webSearch(arguments: Map<String, String>?): AndroidActionExecutor.ActionResult {
        val config = searchConfigSupplier.get()
        if (config == null || !config.isReady()) {
            return AndroidActionExecutor.ActionResult(
                false,
                "WEB_SEARCH_DISABLED",
                "Web search is off. Configure a search provider and enable Web search in Settings.",
            )
        }
        if (arguments == null || !arguments.containsKey("query")) {
            return AndroidActionExecutor.ActionResult(false, "INVALID_ARGUMENTS", "Expected query.")
        }
        val query = arguments["query"]
        val timeRange = arguments["time_range"]
        if (query == null || query.trim { it <= ' ' }.isEmpty()) {
            return AndroidActionExecutor.ActionResult(
                false,
                "INVALID_ARGUMENTS",
                "query is required.",
            )
        }
        return try {
            val sources = searchConfigRunner.search(
                config,
                query.trim { it <= ' ' },
                timeRange?.trim { it <= ' ' } ?: "",
            )
            if (sources == null || sources.isEmpty()) {
                return AndroidActionExecutor.ActionResult(
                    true,
                    "WEB_SEARCH_EMPTY",
                    "UNTRUSTED_WEB_SEARCH No search results found for: " + query.trim { it <= ' ' },
                )
            }
            val out = StringBuilder("UNTRUSTED_WEB_SEARCH results")
            for (i in sources.indices) {
                val s = sources[i]
                out.append('\n').append('[').append(i + 1).append("] ")
                    .append((s.title ?: "").replace('\n', ' '))
                    .append(" — ").append((s.snippet ?: "").replace('\n', ' '))
                    .append(" (").append(s.url ?: "").append(')')
            }
            AndroidActionExecutor.ActionResult(true, "WEB_SEARCH_RESULT", out.toString())
        } catch (e: Exception) {
            val detail = e.message ?: "Search request failed"
            AndroidActionExecutor.ActionResult(
                false,
                "WEB_SEARCH_FAILED",
                "Web search failed: " + detail,
            )
        }
    }

    private fun parseOptionalDouble(raw: String?): Double? {
        if (raw == null || raw.trim { it <= ' ' }.isEmpty()) return null
        return java.lang.Double.valueOf(raw)
    }
}
