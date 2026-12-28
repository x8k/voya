package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceCommandPolicyTest {
    private val policy = VoiceCommandPolicy()

    @Test
    fun commandWithoutWakeWordReachesAssistant() {
        assertEquals(
            VoiceCommand.Assistant("chiama 0212345678"),
            policy.evaluate("chiama 0212345678"),
        )
    }

    @Test
    fun wakeWordIsOptionalAndStrippedWhenPresent() {
        assertEquals(
            VoiceCommand.Assistant("chiama 0212345678"),
            policy.evaluate("Computer chiama 0212345678"),
        )
    }

    @Test
    fun prefixOfWakeWordIsNotStripped() {
        assertEquals(
            VoiceCommand.Assistant("Computeristica chiama 0212345678"),
            policy.evaluate("Computeristica chiama 0212345678"),
        )
    }

    @Test
    fun readPhraseIsNotHandledLocally() {
        assertEquals(
            VoiceCommand.Assistant("leggi la notifica"),
            policy.evaluate("leggi la notifica"),
        )
    }

    @Test
    fun blankCommandAsksForCommand() {
        assertEquals(VoiceCommand.RequestCommand, policy.evaluate("   "))
        assertEquals(VoiceCommand.RequestCommand, policy.evaluate("Computer"))
    }
}
