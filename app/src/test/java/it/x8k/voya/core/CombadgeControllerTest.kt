package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CombadgeControllerTest {
    private val directExecutor = Executor { it.run() }
    private val store = InMemoryPendingNotificationStore()
    private val speechInput = FakeSpeechInput()
    private val speechOutput = FakeSpeechOutput()
    private val directives = mutableListOf<AssistantDirective>()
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
        speechInput.commandTranscript("chiama 0212345678")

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
        speechInput.commandTranscript("leggi la notifica")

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
            listOf(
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
        speechInput.commandTranscript("leggi")

        assertFalse(receivedContext?.allowNotificationRead == true)
        assertEquals(1, gatewayCalls)
        assertTrue(directives.single() is AssistantDirective.Speak)
    }

    @Test
    fun blankCommandProducesSpokenPrompt() {
        val controller = controller(AssistantGateway { _, _ -> AssistantDirective.Speak("unused") })

        controller.onTranscript("   ")

        assertEquals(listOf("Dimmi il comando."), speechOutput.spoken)
        assertEquals(0, gatewayCalls)
        assertTrue(directives.isEmpty())
    }

    @Test
    fun gatewayFailureProducesGenericError() {
        val controller = controller(
            AssistantGateway { _, _ -> throw AssistantException("private details") },
        )

        controller.onTranscript("chiama 0212345678")

        assertEquals(listOf("Il servizio Mistral non è raggiungibile."), speechOutput.spoken)
    }

    @Test
    fun configurationFailureProducesActionableError() {
        val controller = controller(
            AssistantGateway { _, _ ->
                throw AssistantException("private details", "Configura la chiave in Configurazione.")
            },
        )

        controller.onTranscript("Computer chiama 0212345678")

        assertEquals(listOf("Configura la chiave in Configurazione."), speechOutput.spoken)
    }

    @Test
    fun spokenDirectiveIsSanitizedBeforeReachingSpeechOutput() {
        val controller = controller(
            AssistantGateway { _, _ -> AssistantDirective.Speak("**Pronto** ✅ :)") },
        )

        controller.onTranscript("stato")

        assertEquals(listOf("Pronto"), speechOutput.spoken)
    }

    @Test
    fun partialWakeWordStopsSpeechAndFinalTranscriptBecomesCommand() {
        val controller = controller(commandGateway())
        controller.onTranscript("stato")
        assertEquals(1, speechInput.bargeInStarts)

        speechInput.partialTranscript("Computer")

        assertEquals(1, speechOutput.stopCalls)
        speechInput.finalTranscript("Computer chiama 0212345678")

        assertEquals(2, gatewayCalls)
        assertEquals("chiama 0212345678", lastCommand)
        assertEquals(AssistantDirective.DialPhone("0212345678"), directives.last())
    }

    @Test
    fun finalOnlyWakeWordAlsoStopsSpeech() {
        val controller = controller(commandGateway())
        controller.onTranscript("stato")

        speechInput.finalTranscript("Computer chiama 0212345678")

        assertEquals(1, speechOutput.stopCalls)
        assertEquals(2, gatewayCalls)
        assertEquals("chiama 0212345678", lastCommand)
    }

    @Test
    fun finalTranscriptWithoutWakeWordDoesNotStopSpeech() {
        val controller = controller(commandGateway())
        controller.onTranscript("stato")

        speechInput.finalTranscript("testo senza wake word")

        assertEquals(0, speechOutput.stopCalls)
        assertEquals(1, gatewayCalls)
        assertEquals(2, speechInput.bargeInStarts)
    }

    @Test
    fun interruptDropsQueuedDirective() {
        val callbacks = mutableListOf<Runnable>()
        val controller = controller(
            commandGateway(),
            callbackExecutor = Executor { callbacks.add(it) },
        )
        controller.onTranscript("stato")
        assertEquals(1, gatewayCalls)

        controller.interrupt()
        callbacks.forEach { it.run() }

        assertTrue(directives.isEmpty())
        assertTrue(speechOutput.spoken.isEmpty())
    }

    @Test
    fun interruptDropsQueuedGatewayRequest() {
        val requests = mutableListOf<Runnable>()
        val controller = controller(
            commandGateway(),
            ioExecutor = Executor { requests.add(it) },
        )
        controller.onTranscript("stato")

        controller.interrupt()
        requests.forEach { it.run() }

        assertEquals(0, gatewayCalls)
        assertTrue(directives.isEmpty())
    }

    @Test
    fun naturalSpeechFinishInvalidatesLateBargeInResult() {
        val controller = controller(commandGateway())
        controller.onTranscript("stato")
        speechOutput.finishSpeech()

        speechInput.finalTranscript("Computer chiama 0212345678")

        assertEquals(1, gatewayCalls)
        assertEquals(1, directives.size)
    }

    @Test
    fun manualInterruptInvalidatesLateCommandRecognition() {
        val controller = controller(commandGateway())
        controller.onCombadgePressed()

        controller.interrupt()
        speechInput.commandTranscript("stato")

        assertEquals(0, gatewayCalls)
        assertTrue(directives.isEmpty())
    }

    @Test
    fun manualInterruptInvalidatesLateRecognitionResults() {
        val controller = controller(commandGateway())
        controller.onTranscript("stato")

        controller.interrupt()
        speechInput.finalTranscript("Computer chiama 0212345678")

        assertEquals(1, speechOutput.stopCalls)
        assertEquals(1, gatewayCalls)
    }

    @Test
    fun staleTimeoutCannotStopNewSession() {
        val controller = controller(commandGateway())
        val first = requireNotNull(controller.onCombadgePressed())
        assertEquals(first, controller.currentSessionToken())
        controller.interrupt()
        assertEquals(null, controller.currentSessionToken())
        val second = requireNotNull(controller.onCombadgePressed())

        assertEquals(second, controller.currentSessionToken())
        assertFalse(controller.isCurrentSession(first))
        assertTrue(controller.isCurrentSession(second))
        assertFalse(controller.stopSession(first))
        speechInput.commandTranscript("stato")

        assertEquals(1, gatewayCalls)
        assertTrue(controller.stopSession(second))
    }

    @Test
    fun newTextSessionDropsOlderQueuedGatewayResult() {
        val requests = mutableListOf<Runnable>()
        val controller = controller(
            commandGateway(),
            ioExecutor = Executor { requests.add(it) },
        )
        controller.onTranscript("stato")
        controller.onTranscript("chiama 0212345678")
        assertEquals(2, requests.size)

        requests[0].run()
        assertEquals(0, gatewayCalls)
        requests[1].run()

        assertEquals(1, gatewayCalls)
        assertEquals("chiama 0212345678", lastCommand)
    }

    @Test
    fun newTextSessionDropsOlderQueuedDirective() {
        val callbacks = mutableListOf<Runnable>()
        val controller = controller(
            commandGateway(),
            callbackExecutor = Executor { callbacks.add(it) },
        )
        controller.onTranscript("stato")
        controller.onTranscript("chiama 0212345678")
        assertEquals(2, callbacks.size)

        callbacks.forEach { it.run() }

        assertEquals(
            listOf<AssistantDirective>(AssistantDirective.DialPhone("0212345678")),
            directives,
        )
    }

    @Test
    fun inFlightGatewayResultCannotDispatchIntoNewTextSession() {
        val oldStarted = CountDownLatch(1)
        val releaseOld = CountDownLatch(1)
        val ioExecutor = Executors.newSingleThreadExecutor()
        val callbacks = mutableListOf<Runnable>()
        val gateway = AssistantGateway { command, _ ->
            if (command == "stato") {
                oldStarted.countDown()
                check(releaseOld.await(5, TimeUnit.SECONDS))
                AssistantDirective.Speak("vecchia")
            } else {
                AssistantDirective.DialPhone("0212345678")
            }
        }
        val controller = controller(
            gateway,
            ioExecutor = ioExecutor,
            callbackExecutor = Executor { callbacks.add(it) },
        )
        try {
            controller.onTranscript("stato")
            assertTrue(oldStarted.await(5, TimeUnit.SECONDS))
            controller.onTranscript("chiama 0212345678")
            releaseOld.countDown()
            ioExecutor.shutdown()

            assertTrue(ioExecutor.awaitTermination(5, TimeUnit.SECONDS))
            callbacks.forEach { it.run() }

            assertEquals(2, gatewayCalls)
            assertEquals(
                listOf<AssistantDirective>(AssistantDirective.DialPhone("0212345678")),
                directives,
            )
        } finally {
            releaseOld.countDown()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun checkedSpeechForwardsEveryTerminalResult() {
        lateinit var sessionOutput: SpeechOutput
        val controller = controller(
            AssistantGateway { _, _ -> AssistantDirective.DialPhone("0212345678") },
            onSessionOutput = { sessionOutput = it },
        )
        controller.onTranscript("stato")
        val expected = listOf(SpeechResult.DONE, SpeechResult.ERROR, SpeechResult.STOPPED)
        val results = mutableListOf<SpeechResult>()

        expected.forEach { result ->
            sessionOutput.speakChecked("Test", onStart = {}, onComplete = results::add)
            speechOutput.finishSpeech(result)
        }

        assertEquals(expected, results)
    }

    @Test
    fun checkedSpeechAfterSessionEndCompletesAsStopped() {
        lateinit var sessionOutput: SpeechOutput
        val controller = controller(
            AssistantGateway { _, _ -> AssistantDirective.DialPhone("0212345678") },
            onSessionOutput = { sessionOutput = it },
        )
        controller.onTranscript("stato")
        controller.interrupt()
        var result: SpeechResult? = null

        sessionOutput.speakChecked(
            "Test",
            onStart = { error("Non deve avviare una sessione terminata") },
            onComplete = { result = it },
        )

        assertEquals(SpeechResult.STOPPED, result)
    }

    private var lastCommand: String? = null

    private fun commandGateway() = AssistantGateway { command, _ ->
        lastCommand = command
        if (command == "stato") {
            AssistantDirective.Speak("Risposta da interrompere")
        } else {
            AssistantDirective.DialPhone("0212345678")
        }
    }

    private fun controller(
        gateway: AssistantGateway,
        window: NotificationInteractionWindow = NotificationInteractionWindow(),
        ioExecutor: Executor = directExecutor,
        callbackExecutor: Executor = directExecutor,
        onSessionOutput: (SpeechOutput) -> Unit = {},
    ): CombadgeController {
        val countingGateway = AssistantGateway { command, context ->
            gatewayCalls += 1
            gateway.interpret(command, context)
        }
        return CombadgeController(
            speechInput = speechInput,
            gatewayProvider = AssistantGatewayProvider { countingGateway },
            directiveHandlerFactory = { output ->
                onSessionOutput(output)
                DirectiveHandler { directive ->
                    directives.add(directive)
                    if (directive is AssistantDirective.Speak) {
                        output.speak(directive.text)
                    }
                }
            },
            speechOutput = speechOutput,
            store = store,
            notificationWindow = window,
            ioExecutor = ioExecutor,
            callbackExecutor = callbackExecutor,
        )
    }

    private class FakeSpeechInput : SpeechInput {
        private var commandCallback: ((String) -> Unit)? = null
        private var finalCallback: ((String) -> Unit)? = null
        private var partialCallback: ((String) -> Unit)? = null
        var bargeInStarts = 0

        override fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit) {
            commandCallback = onTranscript
        }

        override fun startListening(
            onTranscript: (String) -> Unit,
            onPartialTranscript: (String) -> Unit,
            onError: () -> Unit,
        ) {
            bargeInStarts += 1
            finalCallback = onTranscript
            partialCallback = onPartialTranscript
        }

        override fun stop() = Unit
        override fun close() = Unit

        fun commandTranscript(value: String) {
            commandCallback?.invoke(value)
        }

        fun partialTranscript(value: String) {
            partialCallback?.invoke(value)
        }

        fun finalTranscript(value: String) {
            finalCallback?.invoke(value)
        }
    }

    private class FakeSpeechOutput : SpeechOutput {
        val spoken = mutableListOf<String>()
        var stopCalls = 0
        private var activeComplete: ((SpeechResult) -> Unit)? = null

        override fun speak(text: String) {
            spoken.add(text)
        }

        override fun speak(text: String, onStart: () -> Unit, onFinish: () -> Unit) {
            speakChecked(text, onStart) { onFinish() }
        }

        override fun speakChecked(
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            activeComplete?.invoke(SpeechResult.STOPPED)
            spoken.add(text)
            activeComplete = onComplete
            onStart()
        }

        override fun stop() {
            stopCalls += 1
            finishSpeech(SpeechResult.STOPPED)
        }

        fun finishSpeech(result: SpeechResult = SpeechResult.DONE) {
            val callback = activeComplete
            activeComplete = null
            callback?.invoke(result)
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
