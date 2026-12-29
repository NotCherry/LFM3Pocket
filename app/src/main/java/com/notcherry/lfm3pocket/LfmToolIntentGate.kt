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

    private val EXTRA_KEYWORD_SPLIT: java.util.regex.Pattern = java.util.regex.Pattern.compile("\\s+")
    private val EN_CODING_REQUEST: Regex =
        Regex(
            "\\b(write|implement|create|code|generate|show|give)\\s+(?:me\\s+)?(?:a|an|some|the)?\\s*" +
                "(?:\\w+\\s+){0,2}" +
                "(python|javascript|js|typescript|ts|bash|shell|sh|kotlin|java|sql|c\\+\\+|cpp|" +
                "rust|golang|ruby|php|html|css|regex|function|script|algorithm|program|" +
                "snippet|class|method|loop|query)\\b",
        )
    private val EN_CODE_IN_LANG: Regex =
        Regex(
            "\\b(in|with|using)\\s+" +
                "(python|javascript|bash|kotlin|java|sql|c\\+\\+|cpp|rust|golang|typescript)\\b",
        )
    private val PL_CODING_REQUEST: Regex =
        Regex(
            "\\b(napisz|stw\u00f3rz|stworz|poka\u017c|pokaz|zr\u00f3b|zrob|przygotuj)\\s+" +
                "(?:\\p{L}+\\s+){0,3}" +
                "(skrypt\\p{L}*|funkcj\\p{L}*|kod|program\\p{L}*|algorytm\\p{L}*|klas\\p{L}*|" +
                "zapytani\\p{L}*|przyk\u0142ad\\p{L}*|przyklad\\p{L}*|" +
                "python|bash|javascript|kotlin|java|sql)\\b",
        )
    private val EDUCATIONAL_PREFIXES =
        arrayOf(
            "explain ", "describe ", "define ", "tell me how ",
            "what is a ", "what is an ", "what are ", "what does ",
            "how does ", "how do ", "how to ", "why does ", "why do ",
            "difference between ", "what's the difference",
            "wyt\u0142umacz ", "wyja\u015bnij ", "jak dzia\u0142a", "jak dziala",
            "czym jest ", "co to jest ", "co oznacza ", "r\u00f3\u017cnica mi\u0119dzy",
            "roznica miedzy",
        )
    private val POLITE_PREFIXES =
        arrayOf("please ", "can you ", "could you ", "prosz\u0119 ", "czy mo\u017cesz ", "czy mozesz ")
    private val PERSONAL_OR_DEVICE_ACTIONS =
        arrayOf(
            "my note", "my calendar", "my file", "my folder", "my directory",
            "my workspace", "my vault", "my document", "my schedule", "my meeting",
            "my event", "my reminder", "my alarm", "my contact", "my notification",
            "my setting", "my wifi", "my wi-fi", "my bluetooth", "my volume",
            "in my workspace", "in my vault", "in my folder", "in my files",
            "w moim folderze", "w moich plikach", "w moich notatkach", "w moim katalogu",
            "moje notatki", "moje pliki", "m\u00f3j kalendarz", "moj kalendarz",
            "moje spotkanie", "moje przypomnienie", "moje ustawienia",
            "set a timer", "set an alarm", "ustaw minutnik", "ustaw budzik",
            "turn on flashlight", "turn off flashlight", "turn on the light", "turn off the light",
            "w\u0142\u0105cz latark", "wy\u0142\u0105cz latark",
            "open settings", "otw\u00f3rz ustawienia",
            "turn on wifi", "turn off wifi", "turn on wi-fi", "turn off wi-fi",
            "turn on bluetooth", "turn off bluetooth",
            "w\u0142\u0105cz wifi", "wy\u0142\u0105cz wifi",
            "w\u0142\u0105cz wi-fi", "wy\u0142\u0105cz wi-fi",
            "w\u0142\u0105cz bluetooth", "wy\u0142\u0105cz bluetooth",
            "list my files", "search my notes", "read my ", "create a note", "save a note",
            "add to calendar", "to calendar", "from calendar",
            "dodaj do kalendarz", "do kalendarz", "z kalendarz", "w kalendarz", "sprawd\u017a kalendarz",
        )
    private val UNAMBIGUOUS_DEVICE_WORDS =
        arrayOf(
            "timer", "countdown", "minutnik", "stoper", "odliczanie",
            "alarm", "alarms", "budzik", "budziki", "obud\u017a",
            "reminder", "remind", "przypomnienie", "przypomnij",
            "calendar", "kalendarz", "appointment", "zaplanuj", "agenda",
            "flashlight", "torch", "latarka", "latark\u0119",
            "mute", "g\u0142o\u015bno\u015b\u0107", "wycisz", "\u015bcisz", "podg\u0142o\u015bnij",
            "ustawienia",
            "weather", "forecast", "pogoda", "prognoza",
            "notification", "notifications", "powiadomienie", "powiadomienia",
            "contact", "contacts", "kontakt", "kontakty",
            "sms", "whatsapp", "telegram", "signal", "wiadomo\u015b\u0107", "wy\u015blij",
            "clipboard", "schowek", "skopiuj", "udost\u0119pnij",
            "calculator", "kalkulator", "oblicz", "policz", "przelicz",
            "mcp", "shortcut", "skr\u00f3t",
        )
    private val DIGIT_OR_PERCENT_REGEX = Regex("[\\d%]")
    private val DIGIT_REGEX = Regex("\\d")
    private val ACTION_PHRASES =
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
    private val WORKSPACE_CONTEXT_WORDS =
        arrayOf(
            "list", "read", "open", "show", "search", "find", "create", "save", "write",
            "delete", "remove", "rename", "move", "edit", "update", "check", "summarize",
            "my", "our", "access", "permission", "vault", "workspace", "where", "which",
            "wylistuj", "przeczytaj", "otw\u00f3rz", "poka\u017c", "znajd\u017a", "szukaj",
            "utw\u00f3rz", "stw\u00f3rz", "zapisz", "usu\u0144", "zmie\u0144", "edytuj", "sprawd\u017a",
            "podsumuj", "m\u00f3j", "moja", "moje", "moj\u0105", "mojego", "moim", "mojej", "moich", "moimi",
            "dost\u0119p", "dostep", "folderze", "pliku", "plikach", "plik\u00f3w",
            "notatce", "notatkach", "katalogu", "dokumencie", "dokumentach",
        )
    private val CALENDAR_CONTEXT_WORDS =
        arrayOf(
            "create", "add", "show", "check", "list", "delete", "remove", "move",
            "reschedule", "cancel", "schedule", "set", "book", "plan",
            "my", "next", "upcoming", "today", "tomorrow", "calendar", "when", "at",
            "dodaj", "utw\u00f3rz", "poka\u017c", "sprawd\u017a", "usu\u0144", "odwo\u0142aj",
            "przenie\u015b", "moje", "m\u00f3j", "dzisiaj", "dzi\u015b", "jutro", "nast\u0119pne",
            "kalendarz", "kiedy", "o",
        )
    private val DEVICE_TOGGLE_WORDS =
        arrayOf(
            "open", "show", "change", "adjust", "check", "turn", "toggle",
            "enable", "disable", "connect", "disconnect", "pair", "set",
            "raise", "lower", "increase", "decrease", "up", "down", "mute", "unmute",
            "max", "min", "status", "current", "my", "app", "system", "device",
            "media", "ring", "alarm", "display", "sound", "battery", "location", "permission",
            "otw\u00f3rz", "poka\u017c", "zmie\u0144", "sprawd\u017a", "przejd\u017a",
            "w\u0142\u0105cz", "wy\u0142\u0105cz", "po\u0142\u0105cz", "roz\u0142\u0105cz",
        )
    private val UNIT_WORDS =
        arrayOf(
            "celsius", "fahrenheit", "kelvin", "km", "kilometer", "kilometers",
            "mile", "miles", "meter", "meters", "foot", "feet", "inch", "inches",
            "kg", "kilogram", "kilograms", "pound", "pounds", "lb", "lbs", "oz",
            "gram", "grams", "liter", "liters", "gallon", "gallons",
            "usd", "eur", "pln", "gbp", "currency", "walut",
            "cm", "mm", "mb", "gb", "tb", "mph", "stopni",
        )
    private val TOOL_DISCOVERY_PHRASES =
        arrayOf(
            "what tools", "which tools", "list tools", "show tools", "available tools",
            "search tools", "use a tool", "use tool", "your tools", "have tools",
            "my tools", "run tool", "call tool", "do you have tools",
            "run agent", "start agent", "call agent", "use agent",
            "my agent", "your agent", "agent mode", "uruchom agenta", "u\u017cyj agenta",
            "m\u00f3j agent",
        )

    private val GENERIC_EXTRA_KEYWORDS: Set<String> =
        setOf(
            "tool", "tools", "external", "local", "shortcut", "open",
            "link", "deep", "action", "with", "from", "that", "this", "your",
        )
    private val PASSWORD_WORDS = arrayOf("has\u0142o", "haslo", "password")
    private val QUESTION_WORDS =
        arrayOf("jaki", "jaka", "jakie", "what", "when", "where", "kiedy", "gdzie")
    private val SCHEDULE_WORD = arrayOf("schedule")
    private val CALCULATE_WORD = arrayOf("calculate")
    private val CONVERT_WORD = arrayOf("convert")
    private val WORKSPACE_DIRECT_MARKERS =
        arrayOf(".md", ".txt", ".json", ".xml", "vault", "workspace", "obsidian")
    private val WORKSPACE_DIRECT_WORDS = arrayOf("todo", "wylistuj", "przeczytaj", "zapisz")
    private val WORKSPACE_NOUN_PREFIXES = arrayOf("plik", "folder", "katalog", "notatk", "dokument")
    private val WORKSPACE_NOUN_WORDS =
        arrayOf(
            "note", "notes", "file", "files", "folder", "folders",
            "directory", "directories", "document", "documents",
        )
    private val PERSONAL_POSSESSIVE_WORDS =
        arrayOf(
            "my", "our", "m\u00f3j", "moja", "moje", "moj\u0105", "mojego",
            "moim", "mojej", "moich", "moimi", "nasz",
        )
    private val PERSONAL_TARGET_WORDS =
        arrayOf(
            "vault", "workspace", "notes", "note", "files", "file", "folder",
            "calendar", "alarm", "timer", "reminder", "meeting", "event",
            "todo", "project", "projekt", "code", "kod", "password", "has\u0142o",
            "kalendarz", "spotkani",
        )
    private val VAULT_FACT_TARGET_WORDS =
        arrayOf(
            "key", "klucz", "pin", "token", "secret", "sekret",
            "address", "adres", "api", "login", "username", "ssid", "wifi", "wi-fi",
            "haslo", "office", "biuro", "room", "pok\u00f3j", "pokoj",
        )
    private val PERSONAL_TARGET_PREFIXES =
        arrayOf("plik", "folder", "notatk", "katalog", "dokument", "kalendarz", "spotkani")
    private val VAULT_FACT_PREFIXES = arrayOf("kod", "klucz", "sekret", "adres", "has\u0142", "hasl")
    private val EN_CODE_VERBS =
        arrayOf("write", "example", "code", "script", "function", "snippet", "implement")
    private val CALENDAR_NOUN_WORDS =
        arrayOf("event", "events", "meeting", "wydarzenie", "spotkanie")
    private val DEVICE_TOGGLE_NOUNS = arrayOf("settings", "wifi", "bluetooth", "volume")

    /**
     * Attachment-aware intent gate (single source of truth for `ChatSession`).
     * Standalone greetings bypass tool mode only when no documents or media are attached, so
     * attachment turns with web search enabled stay inside the taint-aware tool loop instead of
     * falling back to an unguarded prefetch search.
     */
    @Suppress("ReturnCount")
    fun shouldEngageToolMode(
        userText: String?,
        useSearch: Boolean,
        caps: Capabilities?,
        hasAttachments: Boolean = false,
    ): Boolean {
        if (!hasAttachments && isCasualGreetingOrAck(userText)) return false
        val c = caps ?: Capabilities.offlineDefaults()
        if (useSearch || c.webSearchEnabled) return true
        val q = userText?.trim { it <= ' ' }?.lowercase(Locale.ROOT).orEmpty()
        if (q.isEmpty()) return false
        if (matchesExtraTools(q, c)) return true
        if (matchesDirectWorkspace(q, c)) return true
        // Coding/explanation prompts stay in fast chat unless they target personal data or a device action.
        return !isCodingOrEducationalQuery(q) && matchesAnyToolIntent(q, c)
    }

    private fun matchesAnyToolIntent(q: String, c: Capabilities): Boolean =
        (c.workspaceReady && matchesWorkspaceIntent(q, c)) ||
            containsAnyWordPrefix(q, "narz\u0119dzi", "narzedzi", "kalendarz") ||
            containsWordIn(q, UNAMBIGUOUS_DEVICE_WORDS) ||
            matchesContextualDeviceIntent(q) ||
            ACTION_PHRASES.any(q::contains)

    /**
     * True when the prompt clearly asks to write code/scripts or explain a general concept,
     * without referencing the user's own workspace/data or an explicit device action.
     */
    @JvmStatic
    fun isCodingOrEducationalPrompt(userText: String?): Boolean {
        val q = userText?.trim { it <= ' ' }?.lowercase(Locale.ROOT).orEmpty()
        return q.isNotEmpty() && isCodingOrEducationalQuery(q)
    }

    private fun isCodingOrEducationalQuery(q: String): Boolean {
        val hasPersonal =
            PERSONAL_OR_DEVICE_ACTIONS.any { q.contains(it) } ||
                (containsWordIn(q, PERSONAL_POSSESSIVE_WORDS) &&
                    (containsWordIn(q, PERSONAL_TARGET_WORDS) ||
                        PERSONAL_TARGET_PREFIXES.any { containsAnyWordPrefix(q, it) }))
        val stripped =
            POLITE_PREFIXES.firstOrNull { q.startsWith(it) }
                ?.let { q.substring(it.length).trimStart() } ?: q
        val isCoding =
            EN_CODING_REQUEST.containsMatchIn(q) ||
                PL_CODING_REQUEST.containsMatchIn(q) ||
                (EN_CODE_IN_LANG.containsMatchIn(q) && containsWordIn(q, EN_CODE_VERBS))
        val isEducational =
            EDUCATIONAL_PREFIXES.any { stripped.startsWith(it) } ||
                q.contains("jak dzia\u0142a") ||
                q.contains("jak dziala")
        return !hasPersonal && (isCoding || isEducational)
    }

    private fun matchesExtraTools(q: String, c: Capabilities): Boolean =
        c.extraTools.any { extra ->
            @Suppress("SENSELESS_COMPARISON")
            if (extra == null) {
                false
            } else {
                val nameMatch =
                    !extra.name.isNullOrEmpty() && q.contains(extra.name.lowercase(Locale.ROOT))
                val kwMatch =
                    extra.keywords.isNotEmpty() &&
                        EXTRA_KEYWORD_SPLIT.split(extra.keywords).any { kw ->
                            kw.length >= 4 && !GENERIC_EXTRA_KEYWORDS.contains(kw) && containsWordIn(q, arrayOf(kw))
                        }
                nameMatch || kwMatch
            }
        }

    private fun matchesWorkspaceIntent(q: String, c: Capabilities): Boolean {
        val labelMatch =
            c.workspaceLabel.length >= 3 && q.contains(c.workspaceLabel.lowercase(Locale.ROOT))
        // Personal/project facts live in the granted vault, not in model memory (#538).
        val directMatch =
            isVaultPersonalQuestion(q) ||
                WORKSPACE_DIRECT_MARKERS.any { q.contains(it) } ||
                containsAnyWordPrefix(q, "skarb") ||
                containsWordIn(q, WORKSPACE_DIRECT_WORDS)
        val hasWorkspaceNoun =
            WORKSPACE_NOUN_PREFIXES.any { containsAnyWordPrefix(q, it) } ||
                containsWordIn(q, WORKSPACE_NOUN_WORDS)
        val contextualMatch =
            hasWorkspaceNoun &&
                (containsWordIn(q, WORKSPACE_CONTEXT_WORDS) || q.contains("co jest w"))
        return labelMatch || directMatch || contextualMatch
    }

    private fun matchesContextualDeviceIntent(q: String): Boolean {
        val hasDigit = DIGIT_REGEX.containsMatchIn(q)
        val mathHit = hasDigit && (containsWordIn(q, CALCULATE_WORD) ||
            (containsWordIn(q, CONVERT_WORD) && containsWordIn(q, UNIT_WORDS)))
        val calContext = containsWordIn(q, CALENDAR_CONTEXT_WORDS)
        val calendarHit = (containsWordIn(q, CALENDAR_NOUN_WORDS) && calContext) ||
            (containsWordIn(q, SCHEDULE_WORD) && (q.startsWith("schedule ") || calContext))
        val toggleHit = (containsWordIn(q, DEVICE_TOGGLE_NOUNS) || q.contains("wi-fi")) &&
            (containsWordIn(q, DEVICE_TOGGLE_WORDS) || DIGIT_OR_PERCENT_REGEX.containsMatchIn(q))
        return mathHit || calendarHit || toggleHit || TOOL_DISCOVERY_PHRASES.any(q::contains)
    }

    /**
     * Personal/project fact question whose answer lives in the granted vault
     * ("Jaki jest kod projektu Hanami?", "What is my project code?").
     * [q] must already be lowercased. Used by the intent gate and by
     * ChatSession deterministic pre-search (#538): the small model does not
     * reliably call fs_search itself, so retrieval runs before generation.
     */
    fun isVaultPersonalQuestion(q: String): Boolean =
        hasDirectVaultFactCue(q, PASSWORD_WORDS) ||
            (
                hasPossessiveQuestion(q, PERSONAL_POSSESSIVE_WORDS, QUESTION_WORDS) &&
                    hasVaultFactTarget(
                        q,
                        PERSONAL_TARGET_WORDS,
                        VAULT_FACT_TARGET_WORDS,
                        PERSONAL_TARGET_PREFIXES,
                        VAULT_FACT_PREFIXES,
                    )
                )

}

private fun containsWordIn(text: String, words: Array<String>): Boolean {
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
private fun containsAnyWordPrefix(text: String, vararg prefixes: String): Boolean {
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

private fun hasDirectVaultFactCue(q: String, passwordWords: Array<String>): Boolean =
    containsAnyWordPrefix(q, "projekt", "project") ||
        q.contains("kod dost") || q.contains("access code") ||
        containsWordIn(q, passwordWords)

private fun hasPossessiveQuestion(
    q: String,
    possessiveWords: Array<String>,
    questionWords: Array<String>,
): Boolean =
    containsWordIn(q, possessiveWords) &&
        (q.contains("?") || containsWordIn(q, questionWords))

private fun hasVaultFactTarget(
    q: String,
    personalTargets: Array<String>,
    vaultTargets: Array<String>,
    personalPrefixes: Array<String>,
    vaultPrefixes: Array<String>,
): Boolean =
    containsWordIn(q, personalTargets) ||
        containsWordIn(q, vaultTargets) ||
        personalPrefixes.any { containsAnyWordPrefix(q, it) } ||
        vaultPrefixes.any { containsAnyWordPrefix(q, it) }

private fun matchesDirectWorkspace(q: String, c: Capabilities): Boolean {
    if (!c.workspaceReady) return false
    val labelMatch =
        c.workspaceLabel.length >= 3 && q.contains(c.workspaceLabel.lowercase(Locale.ROOT))
    return labelMatch ||
        LfmToolIntentGate.isVaultPersonalQuestion(q) ||
        q.contains(".md") || q.contains(".txt") || q.contains(".json") || q.contains(".xml") ||
        q.contains("vault") || q.contains("workspace") || q.contains("obsidian")
}
