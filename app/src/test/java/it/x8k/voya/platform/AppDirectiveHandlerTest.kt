package it.x8k.voya.platform

import it.x8k.voya.core.AssistantDirective
import it.x8k.voya.core.CallChannel
import it.x8k.voya.core.CallRequest
import it.x8k.voya.core.CallRequestNotifier
import it.x8k.voya.core.DirectiveCompletion
import it.x8k.voya.core.SignalLinkBuilder
import it.x8k.voya.core.SpeechOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppDirectiveHandlerTest {
    private val spoken = mutableListOf<String>()
    private val requests = mutableListOf<CallRequest>()
    private val handler = AppDirectiveHandler(
        SpeechOutput { spoken.add(it) },
        CallRequestNotifier { requests.add(it) },
    )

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
    fun speakDirectiveUsesTheExactTextWithoutSideEffects() {
        handler.handle(AssistantDirective.Speak("Risposta di prova"))

        assertEquals(listOf("Risposta di prova"), spoken)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun phoneDirectiveReturnsConfirmationPostedOutcome() {
        val outcome = handler.handleWithCompletion(
            AssistantDirective.DialPhone("+393331234567"),
        )

        assertEquals(
            DirectiveCompletion.ConfirmationPosted(AppDirectiveHandler.PHONE_CONFIRMATION_FEEDBACK),
            outcome,
        )
        assertEquals(
            listOf(CallRequest(CallChannel.PHONE, "+393331234567")),
            requests,
        )
        assertTrue(spoken.isEmpty())
    }

    @Test
    fun internationalSignalDirectiveReturnsConfirmationPostedOutcome() {
        val outcome = handler.handleWithCompletion(
            AssistantDirective.OpenSignalChat("+393331234567"),
        )

        assertEquals(
            DirectiveCompletion.ConfirmationPosted(AppDirectiveHandler.SIGNAL_CONFIRMATION_FEEDBACK),
            outcome,
        )
        assertEquals(
            listOf(CallRequest(CallChannel.SIGNAL, "+393331234567")),
            requests,
        )
        assertTrue(spoken.isEmpty())
    }

    @Test
    fun nonConfirmationDirectivesReturnNoneOutcome() {
        val speakOutcome = handler.handleWithCompletion(
            AssistantDirective.Speak("Risposta di prova"),
        )
        val invalidSignalOutcome = handler.handleWithCompletion(
            AssistantDirective.OpenSignalChat("0212345678"),
        )

        assertEquals(DirectiveCompletion.None, speakOutcome)
        assertEquals(DirectiveCompletion.None, invalidSignalOutcome)
        assertEquals(
            listOf("Risposta di prova", SignalLinkBuilder.INTERNATIONAL_NUMBER_MESSAGE),
            spoken,
        )
        assertTrue(requests.isEmpty())
    }
}
