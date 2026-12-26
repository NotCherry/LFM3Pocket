package com.notcherry.lfm3pocket

/**
 * Deterministic reply-language guard for an explicit reply-language setting.
 *
 * Prompt wording alone does not hold a 2B model in the chosen language when
 * a message tells it to switch (model gate prompt 15 answered in English in
 * ES/PT-BR/DE/HI under every directive wording tried). So the final answer
 * is checked programmatically — weighted stopwords/script, mirroring the
 * model-gate detector — and a confident mismatch triggers one corrective
 * retry in the reply language (see ChatSession). Auto mode is not guarded:
 * only an explicit setting is a hard lock.
 */
object LanguageGuard {
    // Function words plus characteristic vocabulary; words shared by several
    // candidate languages score less than unique words (ES/PT overlap).
    private val STOPWORDS: Map<String, Set<String>> = mapOf(
        "es" to (
            "el la los las un una unos unas de del en y o que es son con por para como más pero su al lo se " +
                "no sí este esta esto cuando donde también muy ya sin sobre entre hasta desde a me te tu tus mi " +
                "mis si ni puedo tengo estoy está están hay gracias hola enero febrero marzo abril mayo junio " +
                "julio agosto septiembre octubre noviembre diciembre será convertir millas kilómetros resumen " +
                "fórmula cálculo"
            ).split(" ").toSet(),
        "pt-br" to (
            "o a os as um uma uns umas de do da dos das em no na nos nas e ou que é são com por para como " +
                "mais mas seu sua ao se não sim este esta isso quando onde também muito já sem sobre entre até " +
                "desde você me te meu minha vou tenho estou está estão obrigado oi amanhã às janeiro fevereiro " +
                "março abril maio junho julho agosto setembro outubro novembro dezembro será daqui converter " +
                "milhas quilômetros resumo fórmula cálculo"
            ).split(" ").toSet(),
        "de" to (
            "der die das den dem des ein eine einen einem einer und oder ist sind in im am an auf mit für von " +
                "zu zum zur als auch nicht sich es ich du er sie wir ihr bei nach vor über unter durch wenn wo " +
                "was wie so noch nur schon sehr mehr um wurde wird bin bist haben hat kann können uhr halb januar " +
                "februar märz april mai juni juli august september oktober november dezember"
            ).split(" ").toSet(),
        "en" to (
            "the a an and or is are was were in on at to for of with as by it this that you i we they he she " +
                "not no yes if when where what how can will would from currently"
            ).split(" ").toSet(),
        "pl" to (
            "i w na z do nie się to jest są jak ale po za od dla przez przy już też tylko bardzo kiedy gdzie " +
                "co który która które ten ta te"
            ).split(" ").toSet(),
    )
    private val DIACRITICS: Map<String, String> = mapOf(
        "es" to "ñ¡¿",
        "pt-br" to "ãõçà",
        "de" to "äöüß",
        "pl" to "ąćęłńóśźż",
    )
    private val FENCED_CODE = Regex("```[\\s\\S]*?(?:```|$)")
    private val INLINE_CODE = Regex("`[^`\\n]*`")
    private val WORD = Regex("""[^\W\d_]+""")
    private val WORD_LANGUAGE_COUNT: Map<String, Int> =
        STOPWORDS.values.flatMap { it }.groupingBy { it }.eachCount()

    private fun stripCode(text: String): String =
        INLINE_CODE.replace(FENCED_CODE.replace(text, " "), " ")

    /** Weighted language scores for [text]; Hindi is script-detected. */
    fun scores(text: String): Map<String, Int> {
        val prose = stripCode(text)
        val words = WORD.findAll(prose.lowercase()).map { it.value }.toList()
        val out = HashMap<String, Int>()
        for ((tag, stopwords) in STOPWORDS) {
            out[tag] = words.filter { it in stopwords }
                .sumOf { if (WORD_LANGUAGE_COUNT[it] == 1) 2 else 1 }
        }
        val lowered = prose.lowercase()
        for ((tag, chars) in DIACRITICS) {
            if (chars.any { it in lowered }) out[tag] = (out[tag] ?: 0) + 4
        }
        return out
    }

    /** Confidently detected language tag, or null when inconclusive. */
    fun detect(text: String): String? {
        val prose = stripCode(text)
        val letters = prose.count { it.isLetter() }
        val devanagari = prose.count { it in 'ऀ'..'ॿ' }
        val ranked = scores(prose).entries.sortedByDescending { it.value }
        return when {
            letters > 0 && devanagari.toDouble() / letters > 0.5 -> "hi"
            ranked.isEmpty() || ranked[0].value < 3 -> null
            ranked.size > 1 && ranked[0].value == ranked[1].value -> null
            else -> ranked[0].key
        }
    }

    /**
     * True when [answer] confidently is not in [expectedTag]: either another
     * language wins outright, or the expected language scores zero while
     * English markers are present (short switch answers like "It's
     * currently 10:30 AM."), or Hindi was expected but the answer is not
     * Devanagari. Numeric/list/code answers score zero everywhere and are
     * never mismatches.
     */
    fun isMismatch(answer: String, expectedTag: String?): Boolean {
        val expected = (AppLanguage.normalize(expectedTag) ?: expectedTag)
            ?.lowercase()
        val prose = stripCode(answer)
        val detected = if (prose.isBlank()) null else detect(prose)
        val scores = scores(prose)
        val letters = prose.count { it.isLetter() }
        val devanagari = prose.count { it in 'ऀ'..'ॿ' }
        return when {
            expected == null || prose.isBlank() -> false
            detected != null -> detected != expected
            expected == "hi" ->
                letters > 10 && devanagari.toDouble() / letters < 0.1
            else -> (scores[expected] ?: 0) == 0 && (scores["en"] ?: 0) >= 2
        }
    }
}
