package it.x8k.brezza.core

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceCommandPolicyTest {
    private val policy = VoiceCommandPolicy()

    @Test
    fun unreadNotificationAllowsReadWithoutWakeWord() {
        assertEquals(
            VoiceCommand.ReadLatestNotification,
            policy.evaluate("Leggi la notifica", hasUnreadNotification = true),
        )
    }

    @Test
    fun readNotificationStillRequiresWakeWordWhenAlreadyRead() {
        assertEquals(
            VoiceCommand.RequestWakeWord,
            policy.evaluate("leggi", hasUnreadNotification = false),
        )
    }

    @Test
    fun wakeWordProducesAssistantCommand() {
        assertEquals(
            VoiceCommand.Assistant("chiama 0212345678"),
            policy.evaluate("Compute chiama 0212345678", hasUnreadNotification = false),
        )
    }
}
