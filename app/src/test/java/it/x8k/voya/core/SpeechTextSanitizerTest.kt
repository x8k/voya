package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun sanitizeFullReachesFixedPointWhenPunctuationCreatesUrl() {
        val appLabel = "A".repeat(262)
        val raw = "$appLabel. www .example.com"
        val sanitized = SpeechTextSanitizer.sanitizeFull(raw)

        assertEquals(280, raw.length)
        assertEquals("$appLabel.", sanitized)
        assertEquals(sanitized, SpeechTextSanitizer.sanitizeFull(sanitized))
        assertEquals(sanitized, SpeechTextSanitizer.sanitize(sanitized))
    }

    @Test
    fun convergedCleanupPreservesPunctuationBeyondFourPasses() {
        listOf(4, 64).forEach { depth ->
            val raw = "[".repeat(depth) + "x" + "](u)".repeat(depth) + " Hello, +39 333."

            assertEquals("x Hello, +39 333.", SpeechTextSanitizer.sanitizeFull(raw))
        }
    }

    @Test
    fun linearScannersPreserveLabelsAndText() {
        assertEquals(
            "Immagine. Testo grassetto",
            SpeechTextSanitizer.sanitizeFull(
                "![Immagine](https://example.com/a). Testo <b>grassetto</b>",
            ),
        )
    }

    @Test(timeout = 10_000)
    fun unmatchedDelimitersAreHandledInLinearTime() {
        listOf("[".repeat(100_000), "<".repeat(100_000)).forEach { raw ->
            val result = SpeechTextSanitizer.sanitizeFullDetailed(raw)

            assertTrue(result.contentComplete)
            assertEquals(raw, result.text)
        }
    }

    @Test
    fun exhaustedBudgetMarksContentIncomplete() {
        val raw = "[[x](u)](u) Hello, +39 333." + " A".repeat(50_000)
        assertEquals(100_027, raw.length)

        val result = SpeechTextSanitizer.sanitizeFullDetailed(raw)

        assertFalse(result.contentComplete)
        assertEquals(result.text, SpeechTextSanitizer.sanitizeFull(result.text))
    }

    @Test
    fun deeplyNestedMarkupUsesBoundedStableFallback() {
        val depth = 100_000
        val raw = "[".repeat(depth) + "x" + "](u)".repeat(depth)

        val sanitized = SpeechTextSanitizer.sanitizeFull(raw)

        assertTrue(sanitized.length < raw.length)
        assertTrue(sanitized.none { it in "[]()<>" })
        assertEquals(sanitized, SpeechTextSanitizer.sanitizeFull(sanitized))
    }

    @Test
    fun deepMarkupRemainsStableAcrossMarkupFamilies() {
        val depth = 32
        val samples = listOf(
            "[".repeat(depth) + "x" + "](u)".repeat(depth),
            "> ".repeat(depth) + "heading",
            "<".repeat(depth) + "x" + ">".repeat(depth),
            "1. ".repeat(depth) + "x",
        )

        samples.forEach { raw ->
            val sanitized = SpeechTextSanitizer.sanitizeFull(raw)
            assertEquals(sanitized, SpeechTextSanitizer.sanitizeFull(sanitized))
        }
    }

    @Test
    fun cancelledFenceStopsLongScanPromptly() {
        var checks = 0
        val fence = {
            checks += 1
            checks < 8
        }
        var cancelled = false

        try {
            SpeechTextSanitizer.sanitizeFullDetailed("[".repeat(1_000_000), fence)
        } catch (_: SpeechProcessingCancelled) {
            cancelled = true
        }

        assertTrue(cancelled)
        assertEquals(8, checks)
    }

    @Test
    fun markupOnlyInputBecomesEmpty() {
        assertEquals("", SpeechTextSanitizer.sanitize("** ✅ :)"))
    }
}
