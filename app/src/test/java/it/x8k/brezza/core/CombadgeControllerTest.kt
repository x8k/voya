package it.x8k.brezza.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

class CombadgeControllerTest {
    private val directExecutor = Executor { it.run() }
    private val store = InMemoryPendingNotificationStore()
    private val speechInput = FakeSpeechInput()
    private val directives = mutableListOf<AssistantDirective>()
    private val spoken = mutableListOf<String>()
    private var gatewayCalls = 0

    @Test
    fun buttonStartsListeningAndCommandReachesHandler() {
        val controller = controller(
            AssistantGateway { command, _ ->
                gatewayCalls += 1
                assertEquals("chiama 0212345678", command)
                AssistantDirective.DialPhone("0212345678")
            },
        )

        controller.onCombadgePressed()
        speechInput.transcript("Compute chiama 0212345678")

        assertEquals(1, gatewayCalls)
        assertEquals(listOf<AssistantDirective>(AssistantDirective.DialPhone("0212345678")), directives)
    }

    @Test
    fun unreadReadCommandBypassesGateway() {
        store.save(notification)
        val controller = controller(
            AssistantGateway { _, _ ->
                throw AssertionError("Gateway must not be called")
            },
        )

        controller.onTranscript("leggi")

        assertEquals(listOf<AssistantDirective>(AssistantDirective.ReadLatestNotification), directives)
        assertEquals(0, gatewayCalls)
    }

    @Test
    fun missingWakeWordProducesSpokenPrompt() {
        val controller = controller(AssistantGateway { _, _ -> AssistantDirective.Speak("unused") })

        controller.onTranscript("chiama 0212345678")

        assertTrue(spoken.single().contains("Compute"))
        assertTrue(directives.isEmpty())
    }

    @Test
    fun gatewayFailureProducesGenericError() {
        val controller = controller(
            AssistantGateway { _, _ -> throw AssistantException("private details") },
        )

        controller.onTranscript("Compute chiama 0212345678")

        assertEquals(listOf("Il servizio Mistral non è raggiungibile."), spoken)
    }

    @Test
    fun configurationFailureProducesActionableError() {
        val controller = controller(
            AssistantGateway { _, _ ->
                throw AssistantException("private details", "Configura la chiave in Configurazione.")
            },
        )

        controller.onTranscript("Compute chiama 0212345678")

        assertEquals(listOf("Configura la chiave in Configurazione."), spoken)
    }

    private fun controller(gateway: AssistantGateway): CombadgeController = CombadgeController(
        speechInput = speechInput,
        gatewayProvider = AssistantGatewayProvider {
            gatewayCalls += 0
            gateway
        },
        directiveHandler = DirectiveHandler { directives.add(it) },
        speechOutput = SpeechOutput { spoken.add(it) },
        store = store,
        ioExecutor = directExecutor,
        callbackExecutor = directExecutor,
    )

    private class FakeSpeechInput : SpeechInput {
        private var onTranscript: ((String) -> Unit)? = null
        var started = false

        override fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit) {
            started = true
            this.onTranscript = onTranscript
        }

        override fun stop() {
            started = false
        }

        override fun close() = Unit

        fun transcript(value: String) {
            onTranscript?.invoke(value)
        }
    }

    private companion object {
        val notification = IncomingNotification(
            id = "1",
            packageName = "example.app",
            title = "Example",
            text = "Hello",
            postedAt = 1L,
        )
    }
}
