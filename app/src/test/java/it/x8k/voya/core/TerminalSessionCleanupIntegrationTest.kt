package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

class TerminalSessionCleanupIntegrationTest {
    @Test
    fun terminalDoneRunsOwnedCleanupExactlyOnce() {
        val fixture = Fixture()
        val token = fixture.controller.onCombadgePressed()!!
        fixture.owner.replace(token)
        fixture.input.transcript("leggimi la notifica di missing")

        fixture.output.completeLast(SpeechResult.DONE)
        fixture.output.completeLast(SpeechResult.DONE)

        assertEquals(1, fixture.cleanups)
        assertFalse(fixture.owner.owns(token))
        assertNull(fixture.controller.currentSessionToken())
    }

    @Test
    fun lateTerminalDoneAndStaleTimeoutCannotCleanUpReplacementSession() {
        val fixture = Fixture()
        val stale = fixture.controller.onCombadgePressed()!!
        fixture.owner.replace(stale)
        fixture.input.transcript("leggimi la notifica di missing")

        val current = fixture.controller.onCombadgePressed()!!
        fixture.owner.replace(current)
        fixture.output.completeLast(SpeechResult.DONE)

        assertFalse(fixture.owner.finishIfOwned(stale) { fixture.cleanups += 1 })
        assertEquals(0, fixture.cleanups)
        assertTrue(fixture.owner.owns(current))
        assertEquals(current, fixture.controller.currentSessionToken())
    }

    @Test
    fun ownerCleanupDoesNotDependOnControllerSessionStillBeingCurrent() {
        val fixture = Fixture()
        val token = fixture.controller.onCombadgePressed()!!
        fixture.owner.replace(token)
        fixture.controller.interrupt()

        assertNull(fixture.controller.currentSessionToken())
        assertFalse(fixture.controller.stopSession(token))
        assertTrue(fixture.owner.finishIfOwned(token) { fixture.cleanups += 1 })
        assertEquals(1, fixture.cleanups)
    }

    private class Fixture {
        val owner = SessionCleanupOwner()
        val input = FakeSpeechInput()
        val output = FakeSpeechOutput()
        var cleanups = 0
        private val directExecutor = Executor { it.run() }
        private val store = InMemoryPendingNotificationStore()
        val controller = CombadgeController(
            speechInput = input,
            gatewayProvider = AssistantGatewayProvider {
                throw AssertionError("Il comando locale non deve creare il provider")
            },
            directiveHandlerFactory = { DirectiveHandler {} },
            notificationProcessorFactory = { speechOutput ->
                LocalNotificationCommandProcessor(store, speechOutput)
            },
            speechOutput = output,
            store = store,
            ioExecutor = directExecutor,
            notificationExecutor = directExecutor,
            callbackExecutor = directExecutor,
            terminalSessionListener = { token, _ ->
                owner.finishIfOwned(token) { cleanups += 1 }
            },
        )
    }

    private class FakeSpeechInput : SpeechInput {
        private var callback: ((String) -> Unit)? = null

        override fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit) {
            callback = onTranscript
        }

        override fun stop() = Unit
        override fun close() = Unit

        fun transcript(value: String) {
            callback?.invoke(value)
        }
    }

    private class FakeSpeechOutput : SpeechOutput {
        data class Request(val text: String, val onComplete: (SpeechResult) -> Unit)

        val requests = mutableListOf<Request>()

        override fun speak(text: String) {
            requests += Request(text) {}
        }

        override fun speakChecked(
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            requests += Request(text, onComplete)
            onStart()
        }

        fun completeLast(result: SpeechResult) {
            requests.last().onComplete(result)
        }
    }
}
