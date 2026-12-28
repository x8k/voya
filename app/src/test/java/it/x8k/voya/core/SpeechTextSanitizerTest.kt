package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextSanitizerTest {
    @Test
    fun removesMarkdownWithoutReadingItsMarkers() {
        assertEquals(
            "Attenzione ora Computer",
            SpeechTextSanitizer.sanitize("**Attenzione** _ora_ `Computer`"),
        )
        assertEquals(
            "Non grassetto e",
            SpeechTextSanitizer.sanitize("\\*Non grassetto\\* e 2️⃣"),
        )
    }

    @Test
    fun convertsHeadingsAndListsAndKeepsAtMostTwoSentences() {
        assertEquals(
            "Stato. Primo.",
            SpeechTextSanitizer.sanitize("## Stato\n- Primo\n1. Secondo\n> Terzo"),
        )
    }

    @Test
    fun keepsTwoSentencesAndDropsTheFollowingOnes() {
        assertEquals(
            "Prima frase. Seconda frase!",
            SpeechTextSanitizer.sanitize("Prima frase. Seconda frase! Terza frase? Quarta frase."),
        )
    }

    @Test
    fun keepsLinkLabelsButRemovesUrls() {
        assertEquals(
            "Documentazione: guida. Sito:",
            SpeechTextSanitizer.sanitize(
                "Documentazione: [guida](https://example.com). Sito: https://example.com",
            ),
        )
    }

    @Test
    fun removesEmojiKeycapsAndEmoticons() {
        assertEquals(
            "Stato operativo",
            SpeechTextSanitizer.sanitize("Stato operativo ✅ 😀 :) :-) ;-) <3 ^_^ O_o 1️⃣ :] :-* :X"),
        )
    }

    @Test
    fun preservesAccentsPhoneNumbersAndPunctuation() {
        val text = "Chiama +39 333 123 4567, grazie."
        assertEquals(text, SpeechTextSanitizer.sanitize(text))
    }

    @Test
    fun limitsVerboseAnswersAtWordBoundary() {
        val result = SpeechTextSanitizer.sanitize("parola ".repeat(100))

        assertTrue(result.length <= SpeechTextSanitizer.MAX_SPOKEN_CHARS)
        assertTrue(result.endsWith("."))
        assertTrue(!result.contains("  "))
    }

    @Test
    fun markupOnlyInputBecomesEmpty() {
        assertEquals("", SpeechTextSanitizer.sanitize("** ✅ :)"))
    }
}
