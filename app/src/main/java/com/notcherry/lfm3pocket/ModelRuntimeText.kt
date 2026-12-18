package com.notcherry.lfm3pocket

import java.util.Locale

/**
 * Pure text helpers extracted verbatim from ModelRuntime (Kotlin-first batch 59).
 *
 * Bodies preserve the original Java semantics exactly, including Java `trim()`
 * (only chars <= ' ' are removed, so e.g. a non-breaking space survives) and
 * the Java regex `\s` class. ModelRuntime keeps thin delegates with the
 * original signatures, so call sites are unchanged. [titleFor] takes the
 * fresh-conversation title as a parameter because the original read it from
 * Android resources via `defaultHistoryTitle()`, which stays in ModelRuntime.
 */
internal object ModelRuntimeText {
    @Suppress("ReturnCount") // Verbatim Java guard returns.
    @JvmStatic
    fun unloadStatusFor(why: String?): String {
        if (why != null && why.startsWith("policy-thermal")) {
            return "Model unloaded due to severe device heat. Reload it in Settings once cooled."
        }
        if (why != null && why.startsWith("policy-memory")) {
            return "Model unloaded due to critical memory pressure. Reload it in Settings to continue."
        }
        if (why != null && why.startsWith("policy-idle")) {
            return "Model unloaded after idle timeout. Reload it in Settings to continue."
        }
        if ("policy-cancel" == why || "policy" == why) {
            return "Model unloaded due to memory or thermal pressure. Reload it in Settings to continue."
        }
        if ("fgs-timeout" == why) {
            return "Background session timed out; model unloaded. Reload it in Settings to continue."
        }
        return "Model unloaded. Selected files remain available for reload."
    }

    @JvmStatic
    fun localeForSpokenText(text: String?): Locale =
        when (val result = LanguageIdGate.detect(text)) {
            is LanguageIdGate.Result.Detected -> result.locale
            LanguageIdGate.Result.Inconclusive -> Locale.US
        }

    @JvmStatic
    fun titleFor(
        question: String?,
        fresh: String,
    ): String {
        var title = if (question == null) fresh else question.replace(Regex("\\s+"), " ").trim { it <= ' ' }
        if (title.length > 60) title = title.substring(0, 57) + "…"
        return if (title.isEmpty()) fresh else title
    }
}
