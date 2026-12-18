package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class LanguageIdGateTest {
    private fun detected(text: String): Locale {
        val result = LanguageIdGate.detect(text)
        assertTrue("expected Detected for: $text, got $result", result is LanguageIdGate.Result.Detected)
        return (result as LanguageIdGate.Result.Detected).locale
    }

    @Test
    fun detectsSupportedLanguages() {
        assertEquals(Locale.US, detected("This is the answer and you can use it for that"))
        assertEquals(Locale("pl"), detected("To jest bardzo ważne i nie może być inaczej"))
        assertEquals(Locale("es"), detected("Esto es para ti y quiero que lo tengas con gracias"))
        assertEquals(Locale("pt", "BR"), detected("Isso é para você e eu quero muito obrigado também"))
        assertEquals(Locale("de"), detected("Das ist nicht für dich und ich kann das auch"))
        assertEquals(Locale("hi"), detected("नमस्ते आप कैसे हैं"))
    }

    @Test
    fun shortOrAmbiguousTextIsInconclusive() {
        assertEquals(LanguageIdGate.Result.Inconclusive, LanguageIdGate.detect(null))
        assertEquals(LanguageIdGate.Result.Inconclusive, LanguageIdGate.detect(""))
        assertEquals(LanguageIdGate.Result.Inconclusive, LanguageIdGate.detect("Hello world"))
        assertEquals(LanguageIdGate.Result.Inconclusive, LanguageIdGate.detect("café über naïve"))
        assertEquals(LanguageIdGate.Result.Inconclusive, LanguageIdGate.detect("ok gracias"))
    }

    @Test
    fun polishDiacriticsAloneStillDetectPolish() {
        assertEquals(Locale("pl"), detected("ŻŹĆ"))
        assertEquals(Locale("pl"), detected("zażółć gęślą"))
    }

    @Test
    fun ttsLocaleUsesGateWithUsFallback() {
        assertEquals(
            Locale("es"),
            ModelRuntimeText.localeForSpokenText("Esto es para ti y quiero que lo tengas con gracias"),
        )
        assertEquals(
            Locale("de"),
            ModelRuntimeText.localeForSpokenText("Das ist nicht für dich und ich kann das auch"),
        )
        assertEquals(Locale.US, ModelRuntimeText.localeForSpokenText("Hello world"))
    }
}
