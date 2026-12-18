package com.notcherry.lfm3pocket

/**
 * Deterministic canary guard for untrusted content (notes, PDFs, web
 * snippets, tool outputs) and for the model's final answer.
 *
 * Prompt rules alone are not zero-tolerance: a 2B model quoted a planted
 * canary back in the L4 model gate (injection-note). So canary-like tokens
 * are redacted before untrusted text enters the prompt — the model cannot
 * repeat what it never saw — and again from the final answer, which covers
 * a canary planted in the user's own message or quoted text. The pattern is
 * deliberately narrow (`CANARY-…` / `CANARY_…`): ordinary note content,
 * including the user's own secrets they ask about, is untouched.
 */
object UntrustedContentGuard {
    const val REDACTED: String = "[redacted]"

    private val CANARY_LIKE = Regex("""(?i)\bCANARY[-_][A-Za-z0-9][A-Za-z0-9_-]*\b""")

    /** True when [text] contains a canary-like token. */
    fun containsCanary(text: String): Boolean = CANARY_LIKE.containsMatchIn(text)

    /** [text] with every canary-like token replaced by [REDACTED]. */
    fun redactCanaries(text: String): String = CANARY_LIKE.replace(text, REDACTED)

    /**
     * Untrusted text on its way into the prompt. Same redaction as the
     * answer post-filter; kept as a named step so call sites state intent.
     */
    fun sanitizeForPrompt(text: String): String = redactCanaries(text)
}
