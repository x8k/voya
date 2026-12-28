package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun buttonStartsListeningAndCommandWithoutWakeWordReachesHandler() {
        val controller = controller(
            AssistantGateway { command, _ ->
                assertEquals("chiama 0212345678", command)
                AssistantDirective.DialPhone("0212345678")
            },
        )

        controller.onCombadgePressed()
        speechInput.transcript("chiama 0212345678")

        assertEquals(1, gatewayCalls)
        assertEquals(listOf<AssistantDirective>(AssistantDirective.DialPhone("0212345678")), directives)
    }

    @Test
    fun notificationWindowAllowsMistralToRead() {
        store.save(notification)
        var receivedContext: AssistantContext? = null
        val window = NotificationInteractionWindow(now = { 1_000L })
        window.open()
        val controller = controller(
            AssistantGateway { _, context ->
                receivedContext = context
                AssistantDirective.ReadLatestNotification
            },
            window,
        )

        controller.onCombadgePressed()
        speechInput.transcript("leggi la notifica")

        assertTrue(receivedContext?.allowNotificationRead == true)
        assertEquals(listOf<AssistantDirective>(AssistantDirective.ReadLatestNotification), directives)
    }

    @Test
    fun readOutsideWindowReachesMistralButDirectiveIsBlocked() {
        store.save(notification)
        var receivedContext: AssistantContext? = null
        val controller = controller(
            AssistantGateway { _, context ->
                receivedContext = context
                AssistantDirective.ReadLatestNotification
            },
        )

        controller.onTranscript("leggi")

        assertEquals(1, gatewayCalls)
        assertFalse(receivedContext?.allowNotificationRead == true)
        assertEquals(
            listOf<AssistantDirective>(
                AssistantDirective.Speak(
                    "Per leggere la notifica, premi il pulsante entro 4 secondi dal segnale.",
                ),
            ),
            directives,
        )
    }

    @Test
    fun expiredWindowDoesNotAllowRead() {
        store.save(notification)
        var now = 1_000L
        val window = NotificationInteractionWindow(now = { now })
        window.open()
        now += 4_001L
        var receivedContext: AssistantContext? = null
        val controller = controller(
            AssistantGateway { _, context ->
                receivedContext = context
                AssistantDirective.ReadLatestNotification
            },
            window,
        )

        controller.onCombadgePressed()
        speechInput.transcript("leggi")

        assertFalse(receivedContext?.allowNotificationRead == true)
        assertEquals(1, gatewayCalls)
        assertTrue(directives.single() is AssistantDirective.Speak)
    }

    @Test
    fun blankCommandProducesSpokenPrompt() {
        val controller = controller(AssistantGateway { _, _ -> AssistantDirective.Speak("unused") })

        controller.onTranscript("   ")

        assertEquals(listOf("Dimmi il comando."), spoken)
        assertEquals(0, gatewayCalls)
        assertTrue(directives.isEmpty())
    }

    @Test
    fun gatewayFailureProducesGenericError() {
        val controller = controller(
            AssistantGateway { _, _ -> throw AssistantException("private details") },
        )

        controller.onTranscript("chiama 0212345678")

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

    private fun controller(
        gateway: AssistantGateway,
        window: NotificationInteractionWindow = NotificationInteractionWindow(),
    ): CombadgeController {
        val countingGateway = AssistantGateway { command, context ->
            gatewayCalls += 1
            gateway.interpret(command, context)
        }
        return CombadgeController(
            speechInput = speechInput,
            gatewayProvider = AssistantGatewayProvider { countingGateway },
            directiveHandler = DirectiveHandler { directives.add(it) },
            speechOutput = SpeechOutput { spoken.add(it) },
            store = store,
            notificationWindow = window,
            ioExecutor = directExecutor,
            callbackExecutor = directExecutor,
        )
    }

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
