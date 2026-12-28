package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordDetectorTest {
    @Test
    fun extractsCommandAndPreservesPhoneNumber() {
        val result = WakeWordDetector.extract("Computer chiama +39 333 123 4567")

        assertEquals(
            WakeWordResult.Command("chiama +39 333 123 4567"),
            result,
        )
    }

    @Test
    fun rejectsMissingWakeWord() {
        assertEquals(WakeWordResult.Missing, WakeWordDetector.extract("chiama 0212345678"))
    }

    @Test
    fun detectsEmptyCommand() {
        assertEquals(WakeWordResult.Empty, WakeWordDetector.extract("computer"))
    }

    @Test
    fun prefixOfWakeWordIsNotTheWakeWord() {
        assertEquals(
            WakeWordResult.Missing,
            WakeWordDetector.extract("Computeristica chiama 0212345678"),
        )
        assertFalse(WakeWordDetector.containsWakeWord("Computeristica interrompi"))
    }

    @Test
    fun detectsWholeWordOnly() {
        assertTrue(WakeWordDetector.containsWakeWord("Per favore, Computer: interrompi"))
        assertFalse(WakeWordDetector.containsWakeWord("computeristica"))
    }
}
