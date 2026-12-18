package com.notcherry.lfm3pocket

import com.notcherry.lfm3pocket.LfmToolCatalog.Capabilities
import java.util.Collections
import java.util.Locale

/**
 * Intent gate for [LfmToolCatalog]: decides whether a user turn stays in fast chat mode
 * or engages the full LFM3 tool loop. Split out verbatim from `LfmToolCatalog.kt`
 * (ADR 0070 batch 54); the catalog keeps the public `@JvmStatic` entry points.
 */
internal object LfmToolIntentGate {
    private val CASUAL_GREETINGS_AND_THANKS: Set<String> =
        Collections.unmodifiableSet(
            HashSet(
                listOf(
                    "hi", "hello", "hey", "heya", "hiya", "yo", "sup",
                    "hi there", "hello there", "hey there",
                    "good morning", "good afternoon", "good evening", "good night",
                    "how are you", "how are you doing", "what's up", "whats up",
                    "hej", "hejo", "hejka", "cześć", "czesc", "siema", "siemka", "siemanko", "elo",
                    "dzień dobry", "dzien dobry", "dobry wieczór", "dobry wieczor", "dobranoc",
                    "witaj", "witam", "jak się masz", "jak sie masz", "co tam", "co słychać", "co slychac",
                    "thanks", "thank you", "thx", "ty",
                    "dzięki", "dzieki", "dziękuję", "dziekuje",
                    "bye", "goodbye", "see ya", "pa", "papa", "nara"
            ),
            ),
        )

    /**
     * True for trivial standalone EN/PL greetings, thanks, and farewells ("hi", "hej", "thanks")
     * that should answer immediately in fast chat mode without triggering web search or tools.
     * Deliberately excludes affirmative/negative answers ("yes", "tak", "ok", "sure") so replies
     * to an assistant's follow-up question can still engage web search or tools.
     */
    @Suppress("ReturnCount")
    fun isCasualGreetingOrAck(userText: String?): Boolean {
        if (userText == null) return false
        val trimmed = userText.trim { it <= ' ' }
        if (trimmed.isEmpty() || trimmed.length > 40) return false
        val norm = StringBuilder(trimmed.length)
        var prevSpace = false
        for (ch in trimmed) {
            if (Character.isWhitespace(ch)) {
                if (!prevSpace && norm.isNotEmpty()) {
                    norm.append(' ')
                    prevSpace = true
                }
            } else if ("!?.\u2026,:;~".indexOf(ch) < 0) {
                norm.append(ch.lowercaseChar())
                prevSpace = false
            }
        }
        val key = norm.toString().trim { it <= ' ' }
        return key.isNotEmpty() && CASUAL_GREETINGS_AND_THANKS.contains(key)
    }

    /**
     * Lightweight EN/PL intent gate so casual offline chat (greetings, recipes, knowledge, writing,
     * explanations) uses the fast 23-token chat prompt with full ngram-mod speculative decoding,
     * while device actions, web search, workspace notes/files, calendar, timers, and external tools
     * seamlessly engage the full LFM3 tool loop.
     */
    fun shouldEngageToolMode(
        userText: String?,
        useSearch: Boolean,
        caps: Capabilities?,
    ): Boolean = shouldEngageToolMode(userText, useSearch, caps, false)

    /**
     * Attachment-aware intent gate (single source of truth for `ChatSession`).
     * Standalone greetings bypass tool mode only when no documents or media are attached, so
     * attachment turns with web search enabled stay inside the taint-aware tool loop instead of
     * falling back to an unguarded prefetch search.
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod", "ReturnCount", "ComplexCondition", "LoopWithTooManyJumpStatements", "NestedBlockDepth", "MaxLineLength")
    fun shouldEngageToolMode(
        userText: String?,
        useSearch: Boolean,
        caps: Capabilities?,
        hasAttachments: Boolean,
    ): Boolean {
        if (!hasAttachments && isCasualGreetingOrAck(userText)) return false
        if (useSearch) return true
        val c = caps ?: Capabilities.offlineDefaults()
        if (c.webSearchEnabled) return true
        if (userText == null) return false
        val q = userText.trim { it <= ' ' }.lowercase(Locale.ROOT)
        if (q.isEmpty()) return false

        // Check configured custom shortcut / MCP tool names & distinctive keywords first.
        for (extra in c.extraTools) {
            @Suppress("SENSELESS_COMPARISON")
            if (extra == null) continue
            if (!extra.name.isNullOrEmpty() && q.contains(extra.name.lowercase(Locale.ROOT))) {
                return true
            }
            if (extra.keywords.isNotEmpty()) {
                for (kw in java.util.regex.Pattern.compile("\\s+").split(extra.keywords)) {
                    if (kw.length < 4 || isGenericExtraKeyword(kw)) continue
                    if (containsAnyWord(q, kw)) return true
                }
            }
        }

        // Workspace / local file / note cues when a vault is mounted (EN + PL inflections).
        if (c.workspaceReady) {
            if (c.workspaceLabel.isNotEmpty() && c.workspaceLabel.length >= 3 &&
                q.contains(c.workspaceLabel.lowercase(Locale.ROOT))
            ) {
                return true
            }
            // Personal/project facts live in the granted vault, not in model memory:
            // "Jaki jest kod projektu Hanami?" must ground in fs_search + citation
            // instead of hallucinating in fast chat (#538).
            if (isVaultPersonalQuestion(q)) {
                return true
            }
            if (q.contains(".md") || q.contains(".txt") || q.contains(".json") || q.contains(".xml") ||
                q.contains("vault") || q.contains("workspace") || q.contains("obsidian") ||
                containsAnyWordPrefix(q, "plik", "folder", "katalog", "notatk", "dokument", "skarb") ||
                containsAnyWord(
                    q,
                    "note", "notes", "file", "files", "folder", "folders",
                    "directory", "directories", "document", "documents", "todo",
                    "wylistuj", "przeczytaj", "zapisz",
                )
            ) {
                return true
            }
        }

        // Device actions, calendar, timers, alarms, reminders, clock, weather, contacts,
        // notifications, messaging, calculator/units, clipboard/share, and tool discovery.
        if (containsAnyWordPrefix(q, "narz\u0119dzi", "narzedzi") ||
            containsAnyWord(
                q,
                "timer", "countdown", "minutnik", "stoper", "odliczanie",
                "alarm", "alarms", "budzik", "budziki", "obud\u017a",
                "reminder", "remind", "przypomnienie", "przypomnij",
                "calendar", "kalendarz", "schedule", "appointment", "meeting",
                "wydarzenie", "spotkanie", "zaplanuj", "agenda", "event", "events",
                "flashlight", "torch", "latarka", "latark\u0119",
                "volume", "mute", "g\u0142o\u015bno\u015b\u0107", "wycisz", "\u015bcisz", "podg\u0142o\u015bnij",
                "settings", "ustawienia", "wifi", "bluetooth",
                "weather", "forecast", "pogoda", "prognoza",
                "notification", "notifications", "powiadomienie", "powiadomienia",
                "contact", "contacts", "kontakt", "kontakty",
                "sms", "whatsapp", "telegram", "signal", "wiadomo\u015b\u0107", "wy\u015blij",
                "clipboard", "schowek", "skopiuj", "udost\u0119pnij",
                "calculator", "calculate", "kalkulator", "oblicz", "policz", "przelicz",
                "convert", "celsius", "fahrenheit", "kilometers", "miles",
                "tool", "tools", "mcp", "shortcut", "skr\u00f3t", "agent", "agenta",
            )
        ) {
            return true
        }

        // Multi-word EN/PL action phrases (avoid triggering on casual words like "time", "open", "search").
        val phrases =
            arrayOf(
                "what time", "current time", "what date", "what day is", "today's date",
                "kt\u00f3ra godzina", "jaka godzina", "jaki dzi\u015b dzie\u0144", "jaka dzi\u015b data",
                "open app", "launch app", "otw\u00f3rz aplikacj", "uruchom aplikacj",
                "send a message", "draft a message", "text message", "napisz wiadomo\u015b\u0107",
                "copy to clipboard", "share this", "turn on the light", "turn off the light",
                "w\u0142\u0105cz latark", "wy\u0142\u0105cz latark", "ustaw minutnik", "ustaw budzik",
                "dodaj do kalendarz", "sprawd\u017a kalendarz", "szukaj w sieci", "search the web",
                "search my notes", "read my ", "list my files", "create a note", "save a note",
                "what folder", "which folder", "what files", "which files", "what tools",
                "what can you access", "do czego masz dost\u0119p", "jakie masz dost\u0119p",
            )
        for (phrase in phrases) {
            if (q.contains(phrase)) return true
        }
        return false
    }

    /**
     * Personal/project fact question whose answer lives in the granted vault
     * ("Jaki jest kod projektu Hanami?", "What is my project code?").
     * [q] must already be lowercased. Used by the intent gate and by
     * ChatSession deterministic pre-search (#538): the small model does not
     * reliably call fs_search itself, so retrieval runs before generation.
     */
    fun isVaultPersonalQuestion(q: String): Boolean =
        containsAnyWordPrefix(q, "projekt", "project") ||
            q.contains("kod dost") || q.contains("access code") ||
            containsAnyWord(q, "hasło", "haslo", "password") ||
            (containsAnyWord(q, "mój", "moja", "moje", "moim", "mojej", "my") &&
                (q.contains("?") ||
                    containsAnyWord(q, "jaki", "jaka", "jakie", "what", "when", "where", "kiedy", "gdzie")))

    private fun isGenericExtraKeyword(kw: String): Boolean =
        kw == "tool" || kw == "tools" || kw == "external" ||
            kw == "local" || kw == "shortcut" || kw == "open" ||
            kw == "link" || kw == "deep" || kw == "action" ||
            kw == "with" || kw == "from" || kw == "that" ||
            kw == "this" || kw == "your"

    private fun containsAnyWord(
        text: String,
        vararg words: String,
    ): Boolean {
        val len = text.length
        for (word in words) {
            var idx = text.indexOf(word)
            while (idx >= 0) {
                val startOk = idx == 0 || !text[idx - 1].isLetterOrDigit()
                val end = idx + word.length
                val endOk = end == len || !text[end].isLetterOrDigit()
                if (startOk && endOk) return true
                idx = text.indexOf(word, idx + 1)
            }
        }
        return false
    }

    /** Matches words starting with any of `prefixes` (useful for Polish inflected stems). */
    private fun containsAnyWordPrefix(
        text: String,
        vararg prefixes: String,
    ): Boolean {
        for (prefix in prefixes) {
            var idx = text.indexOf(prefix)
            while (idx >= 0) {
                val startOk = idx == 0 || !text[idx - 1].isLetterOrDigit()
                if (startOk) return true
                idx = text.indexOf(prefix, idx + 1)
            }
        }
        return false
    }
}
