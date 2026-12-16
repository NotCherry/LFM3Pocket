package com.notcherry.lfm3pocket

@Suppress("CyclomaticComplexMethod")
internal fun compactToolSummary(request: ToolRegistry.Request?): String {
    if (request == null) return ""
    return when (request) {
        is ToolRegistry.FsListRequest -> request.path?.takeIf { it.isNotEmpty() } ?: "/"
        is ToolRegistry.FsSearchRequest -> truncateInline(request.query, 64)
        is ToolRegistry.FsReadRequest -> truncateInline(request.path, 64)
        is ToolRegistry.NoteCreateRequest -> truncateInline(request.title, 64)
        is ToolRegistry.FsWriteRequest -> truncateInline(request.path, 64)
        is ToolRegistry.FsAppendRequest -> truncateInline(request.path, 64)
        is ToolRegistry.FsEditRequest -> truncateInline(request.path, 64)
        is ToolRegistry.FsDeleteRequest -> truncateInline(request.path, 64)
        is ToolRegistry.SearchToolsRequest -> truncateInline(request.query, 64)
        is ToolRegistry.WebSearchRequest -> truncateInline(request.query, 64)
        is ToolRegistry.CalculatorRequest -> truncateInline(request.expression, 64)
        is ToolRegistry.WeatherRequest ->
            request.location?.takeIf { it.isNotEmpty() }?.let { truncateInline(it, 64) } ?: ""
        is ToolRegistry.TimerRequest -> {
            val label: String? = request.label
            if (label != null && label.isNotEmpty()) {
                request.seconds.toString() + "s · " + truncateInline(label, 40)
            } else {
                request.seconds.toString() + "s"
            }
        }
        is ToolRegistry.CreateEventRequest -> truncateInline(request.title, 64)
        is ToolRegistry.LookupContactRequest -> truncateInline(request.query, 64)
        is ToolRegistry.CurrentTimeRequest ->
            request.timezone?.takeIf { it.isNotEmpty() }?.let { truncateInline(it, 48) } ?: "local"
        else -> firstArgSummary(request.arguments)
    }
}

@Suppress("CyclomaticComplexMethod", "ReturnCount")
internal fun compactToolSummaryFromJson(wireName: String?, argumentsJson: String?): String {
    if (argumentsJson == null || argumentsJson.javaTrim().isEmpty()) {
        return if (wireName == "fs_list") "/" else ""
    }
    return try {
        val parsed = StrictToolJson.parseBounded(argumentsJson, 32_768, 6, 64)
        if (parsed !is Map<*, *>) return ""
        @Suppress("UNCHECKED_CAST")
        val args = parsed as Map<String, Any?>
        when {
            wireName == "fs_list" -> {
                val path = args["path"]
                val summary = if (path == null) "" else java.lang.String.valueOf(path).javaTrim()
                if (summary.isEmpty()) "/" else truncateInline(summary, 64)
            }
            wireName == "set_timer" && args.containsKey("seconds") -> {
                val labelValue = args["label"]
                val label = if (labelValue == null) "" else java.lang.String.valueOf(labelValue).javaTrim()
                val seconds = java.lang.String.valueOf(args["seconds"])
                if (label.isEmpty()) seconds + "s" else seconds + "s · " + truncateInline(label, 40)
            }
            else -> preferredArgSummary(args) ?: firstArgSummary(args)
        }
    } catch (ignored: RuntimeException) {
        ""
    }
}

private fun preferredArgSummary(args: Map<String, Any?>): String? {
    for (key in arrayOf("path", "query", "title", "expression", "location", "package", "text")) {
        if (args.containsKey(key)) {
            val value = java.lang.String.valueOf(args[key]).javaTrim()
            if (value.isNotEmpty()) return truncateInline(value, 64)
        }
    }
    return null
}

@Suppress("ReturnCount")
private fun firstArgSummary(args: Map<String, Any?>?): String {
    if (args == null || args.isEmpty()) return ""
    for (entry in args.entries) {
        val value = entry.value
        if (value != null) {
            val summary = java.lang.String.valueOf(value).javaTrim()
            if (summary.isNotEmpty()) return truncateInline(summary, 64)
        }
    }
    return ""
}

private fun truncateInline(value: String?, max: Int): String {
    if (value == null) return ""
    val clean = value.replace('\n', ' ').replace('\r', ' ').javaTrim()
    return if (clean.length <= max) clean else clean.substring(0, max - 1) + "…"
}

// Java String.trim() semantics (chars <= ' '), not Kotlin's Unicode-aware trim().
internal fun String.javaTrim(): String = trim { it <= ' ' }
