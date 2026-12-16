package com.notcherry.lfm3pocket.dictation

enum class LiveLanguageHint(val wireName: String, val localeCode: String) {
    AUTO("auto", "auto"),
    POLISH("pl", "pl-PL"),
    ENGLISH("en", "en-US");

    companion object {
        fun fromWire(raw: String?): LiveLanguageHint =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}
