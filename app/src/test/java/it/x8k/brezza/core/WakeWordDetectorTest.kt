package it.x8k.brezza.core

import org.junit.Assert.assertEquals
import org.junit.Test

class WakeWordDetectorTest {
    @Test
    fun extractsCommandAndPreservesPhoneNumber() {
        val result = WakeWordDetector.extract("Compute chiama +39 333 123 4567")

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
        assertEquals(WakeWordResult.Empty, WakeWordDetector.extract("compute"))
    }
}
