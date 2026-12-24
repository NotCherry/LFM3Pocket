package com.notcherry.lfm3pocket

import java.util.Locale

/** Closed Polish + English yes/no lexicon for voice confirmation (no model judgment). */
object VoiceConfirmLexicon {
    enum class Decision { APPROVE, REJECT, AMBIGUOUS }

    private val APPROVE = arrayOf(
        "tak", "potwierdzam", "zrob to", "zrób to", "wykonaj",
        "yes", "yeah", "yep", "confirm", "do it", "go ahead", "run it", "proceed",
    )
    private val REJECT = arrayOf(
        "nie", "anuluj", "przestań", "przestan",
        "no", "cancel", "nope", "stop", "abort", "never mind",
    )

    @JvmStatic
    fun matchTranscript(raw: String?): Decision {
        if (raw == null) return Decision.AMBIGUOUS
        val normalized = normalize(raw)
        if (normalized.isEmpty()) return Decision.AMBIGUOUS
        val approve = containsToken(normalized, APPROVE)
        val reject = containsToken(normalized, REJECT)
        if (approve && !reject) return Decision.APPROVE
        if (reject && !approve) return Decision.REJECT
        return Decision.AMBIGUOUS
    }

    @JvmStatic
    fun normalize(raw: String): String {
        var text = raw.trim { it <= ' ' }.lowercase(Locale.ROOT)
        text = text.replace(Regex("[\\p{Punct}\\p{IsPunctuation}]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim { it <= ' ' }
        return text
    }

    private fun containsToken(haystack: String, needles: Array<String>): Boolean {
        for (needle in needles) {
            if (haystack == needle || haystack.startsWith("$needle ") ||
                haystack.endsWith(" $needle") || haystack.contains(" $needle ")
            ) {
                return true
            }
        }
        return false
    }
}
