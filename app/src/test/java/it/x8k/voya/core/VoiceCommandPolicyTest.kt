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
    fun activeNotificationListIsLocalWithOptionalWakeWord() {
        assertEquals(
            VoiceCommand.ReadActiveNotifications,
            policy.evaluate("leggimi le notifiche attive"),
        )
        assertEquals(
            VoiceCommand.ReadActiveNotifications,
            policy.evaluate("Computer leggi le notifiche attive"),
        )
    }

    @Test
    fun specificNotificationQuerySupportsNaturalItalianPrefixes() {
        assertEquals(
            VoiceCommand.ReadNotification("e mail"),
            policy.evaluate("leggimi la notifica della e-mail"),
        )
        assertEquals(
            VoiceCommand.ReadNotification("signal"),
            policy.evaluate("Computer leggimi la notifica di Signal"),
        )
        assertEquals(
            VoiceCommand.ReadNotification("messaggio"),
            policy.evaluate("leggi la notifica del messaggio"),
        )
        assertEquals(
            VoiceCommand.ReadNotification("signal"),
            policy.evaluate("leggimi le notifiche di Signal"),
        )
    }

    @Test
    fun blankMalformedAndNegatedNotificationPhrasesFailClosedLocally() {
        assertEquals(VoiceCommand.InvalidNotification, policy.evaluate("leggimi la notifica"))
        assertEquals(VoiceCommand.InvalidNotification, policy.evaluate("leggimi le notifiche"))
        assertEquals(
            VoiceCommand.InvalidNotification,
            policy.evaluate("non leggimi le notifiche attive"),
        )
    }

    @Test
    fun blankCommandAsksForCommand() {
        assertEquals(VoiceCommand.RequestCommand, policy.evaluate("   "))
        assertEquals(VoiceCommand.RequestCommand, policy.evaluate("Computer"))
    }
}
