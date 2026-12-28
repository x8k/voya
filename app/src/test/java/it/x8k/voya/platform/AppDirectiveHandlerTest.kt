package it.x8k.voya.platform

import it.x8k.voya.core.AssistantDirective
import it.x8k.voya.core.CallChannel
import it.x8k.voya.core.CallRequest
import it.x8k.voya.core.CallRequestNotifier
import it.x8k.voya.core.InMemoryPendingNotificationStore
import it.x8k.voya.core.IncomingNotification
import it.x8k.voya.core.SignalLinkBuilder
import it.x8k.voya.core.SpeechOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppDirectiveHandlerTest {
    private val store = InMemoryPendingNotificationStore()
    private val spoken = mutableListOf<String>()
    private val requests = mutableListOf<CallRequest>()
    private val handler = AppDirectiveHandler(
        store,
        SpeechOutput { spoken.add(it) },
        CallRequestNotifier { requests.add(it) },
    )

    @Test
    fun readLatestSpeaksOnceAndMarksNotificationRead() {
        store.save(notification)

        handler.handle(AssistantDirective.ReadLatestNotification)
        handler.handle(AssistantDirective.ReadLatestNotification)

        assertEquals(
            listOf(
                "Notifica da Signal. Ciao",
                "Non ci sono notifiche da leggere.",
            ),
            spoken,
        )
        assertTrue(store.latest()?.read == true)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun phoneDirectiveCreatesOnlyAConfirmationRequest() {
        handler.handle(AssistantDirective.DialPhone("+393331234567"))

        assertEquals(
            listOf(CallRequest(CallChannel.PHONE, "+393331234567")),
            requests,
        )
        assertTrue(spoken.isEmpty())
    }

    @Test
    fun internationalSignalDirectiveCreatesOnlyAConfirmationRequest() {
        handler.handle(AssistantDirective.OpenSignalChat("+393331234567"))

        assertEquals(
            listOf(CallRequest(CallChannel.SIGNAL, "+393331234567")),
            requests,
        )
        assertTrue(spoken.isEmpty())
    }

    @Test
    fun localSignalDirectiveIsRejectedWithSpokenExplanation() {
        handler.handle(AssistantDirective.OpenSignalChat("0212345678"))

        assertEquals(listOf(SignalLinkBuilder.INTERNATIONAL_NUMBER_MESSAGE), spoken)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun speakDirectiveUsesTheExactText() {
        handler.handle(AssistantDirective.Speak("Risposta di prova"))

        assertEquals(listOf("Risposta di prova"), spoken)
        assertTrue(requests.isEmpty())
    }

    private companion object {
        val notification = IncomingNotification(
            id = "signal-1",
            packageName = "org.thoughtcrime.securesms",
            title = "Signal",
            text = "Ciao",
            postedAt = 1L,
        )
    }
}
