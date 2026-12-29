package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Test

class DemoAssistantGatewayTest {
    private val gateway = DemoAssistantGateway()

    @Test
    fun readCommandHasNoNotificationSideChannel() {
        assertEquals(
            AssistantDirective.Speak("Non ho capito il comando."),
            gateway.interpret("leggi", AssistantContext()),
        )
    }

    @Test
    fun createsPhoneCallDirective() {
        assertEquals(
            AssistantDirective.DialPhone("+393331234567"),
            gateway.interpret("chiama +39 333 123 4567", AssistantContext()),
        )
    }

    @Test
    fun createsSignalChatDirective() {
        assertEquals(
            AssistantDirective.OpenSignalChat("+393331234567"),
            gateway.interpret("chiama su Signal +39 333 123 4567", AssistantContext()),
        )
    }

    @Test
    fun rejectsLocalSignalNumber() {
        assertEquals(
            AssistantDirective.Speak(SignalLinkBuilder.INTERNATIONAL_NUMBER_MESSAGE),
            gateway.interpret("chiama su Signal 02 1234 5678", AssistantContext()),
        )
    }

    @Test
    fun asksForMissingNumber() {
        val directive = gateway.interpret("chiama", AssistantContext())

        assertEquals(AssistantDirective.Speak("Dimmi il numero di telefono."), directive)
    }
}
