package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TextNormalizerTest {
    @Test
    fun normalizesCaseAccentsPunctuationAndWhitespace() {
        assertEquals(
            "cosi +39 333 123",
            TextNormalizer.normalize("  Così,   +39 333-123!  "),
        )
    }

    @Test
    fun keepsAsciiLettersDigitsAndPlus() {
        assertEquals(
            "computer chiama +39 333 123 4567",
            TextNormalizer.normalize("Computer chiama +39 333 123 4567"),
        )
    }

    @Test
    fun punctuationOnlyOrBlankBecomesEmpty() {
        assertEquals("", TextNormalizer.normalize("   "))
        assertEquals("", TextNormalizer.normalize("--- !!!"))
    }
}
