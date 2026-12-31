package it.x8k.voya.platform

import android.Manifest
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import it.x8k.voya.core.AssistantDirective
import it.x8k.voya.core.AssistantGateway
import it.x8k.voya.core.AssistantGatewayProvider
import it.x8k.voya.core.CombadgeController
import it.x8k.voya.core.DirectiveHandler
import it.x8k.voya.core.InMemoryPendingNotificationStore
import it.x8k.voya.core.LocalNotificationCommandProcessor
import it.x8k.voya.core.ManualTimeoutScheduler
import it.x8k.voya.core.SearchRequest
import it.x8k.voya.core.SpeechOutput
import it.x8k.voya.core.SpeechResult
import it.x8k.voya.core.VoiceTerminalCause
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class RecognizerTimeoutIntegrationTest {
    private val context = RuntimeEnvironment.getApplication() as Application
    private val looper = shadowOf(Looper.getMainLooper())
    private val directExecutor = Executor { it.run() }

    @Before
    fun grantMicrophonePermission() {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
    }

    @Test
    fun finalChatAndSearchTranscriptsDestroyRecognizerBeforeProcessingTimeout() {
        listOf("domanda", "cerca meteo").forEach { query ->
            val provider = BlockingProvider()
            val worker = Executors.newSingleThreadExecutor()
            val fixture = ControllerFixture(provider, Executor { worker.execute(it) })
            provider.onEntry = {
                provider.destroyCallsAtEntry.set(fixture.factory.controllers.single().destroyCalls)
            }
            var recognizer: FakeRecognizerController? = null
            try {
                recognizer = fixture.startFinalTranscript(query)
                assertTrue(provider.entered.await(5, TimeUnit.SECONDS))
                assertEquals(1, recognizer.destroyCalls)
                assertEquals(1, provider.destroyCallsAtEntry.get())

                fixture.scheduler.advanceBy(90_000L)

                assertEquals(1, recognizer.destroyCalls)
                assertTrue(fixture.output.requests.isNotEmpty())
            } finally {
                provider.release.countDown()
                worker.shutdown()
                if (!worker.awaitTermination(5, TimeUnit.SECONDS)) {
                    worker.shutdownNow()
                }
                fixture.close()
            }
            assertEquals(1, recognizer!!.destroyCalls)
        }
    }

    @Test
    fun finalChatAndSearchTranscriptsStayDestroyedAcrossTtsStartTimeout() {
        listOf("domanda", "cerca meteo").forEach { query ->
            val fixture = ControllerFixture(ImmediateProvider(), directExecutor)
            var recognizer: FakeRecognizerController? = null
            try {
                recognizer = fixture.startFinalTranscript(query)
                assertEquals(1, recognizer.destroyCalls)
                assertEquals(1, fixture.output.requests.size)

                fixture.scheduler.advanceBy(10_000L)

                assertEquals(VoiceTerminalCause.TIMEOUT, fixture.controller.voiceSnapshot().terminalCause)
                assertEquals(1, recognizer.destroyCalls)
            } finally {
                fixture.close()
            }
            assertEquals(1, recognizer!!.destroyCalls)
        }
    }

    @Test
    fun permanentTerminalDestroyFailureNeverEntersProviderAndTimeoutStillCleansUp() {
        val provider = CountingProvider()
        val fixture = ControllerFixture(provider, directExecutor)
        var recognizer: FakeRecognizerController? = null
        try {
            recognizer = fixture.startCommand()
            recognizer.destroyFailure = IllegalStateException("destroy failed")
            recognizer.listeners.single().onResults(results("domanda"))

            looper.runOneTask()
            assertEquals(0, provider.calls)
            looper.runOneTask()
            assertEquals(0, provider.calls)

            fixture.scheduler.advanceBy(10_000L)

            assertEquals(0, provider.calls)
            assertEquals(VoiceTerminalCause.TIMEOUT, fixture.controller.voiceSnapshot().terminalCause)
        } finally {
            fixture.close()
        }
        assertEquals(3, recognizer!!.destroyCalls)
    }

    private inner class ControllerFixture(
        provider: AssistantGatewayProvider,
        ioExecutor: Executor,
    ) {
        val factory = FakeRecognizerFactory()
        val input = AndroidSpeechInput(context, factory) { true }
        val scheduler = ManualTimeoutScheduler()
        val output = ControllableSpeechOutput()
        val controller = CombadgeController(
            speechInput = input,
            gatewayProvider = provider,
            directiveHandlerFactory = { speechOutput ->
                DirectiveHandler { directive ->
                    if (directive is AssistantDirective.Speak) {
                        speechOutput.speak(directive.text)
                    }
                }
            },
            notificationProcessorFactory = { speechOutput ->
                LocalNotificationCommandProcessor(
                    store = InMemoryPendingNotificationStore(),
                    output = speechOutput,
                )
            },
            speechOutput = output,
            store = InMemoryPendingNotificationStore(),
            ioExecutor = ioExecutor,
            notificationExecutor = directExecutor,
            callbackExecutor = directExecutor,
            searchExecutor = ioExecutor,
            scheduler = scheduler,
        )

        fun startCommand(): FakeRecognizerController {
            checkNotNull(controller.onCombadgePressed())
            looper.idle()
            return factory.controllers.single()
        }

        fun startFinalTranscript(query: String): FakeRecognizerController {
            val recognizer = startCommand()
            recognizer.listeners.single().onResults(results(query))
            looper.idle()
            return recognizer
        }

        fun close() {
            controller.stop()
            input.close()
            looper.idle()
        }
    }

    private class CountingProvider : AssistantGatewayProvider {
        var calls = 0

        override fun get(): AssistantGateway {
            calls += 1
            return AssistantGateway { _, _ -> AssistantDirective.Speak("risposta") }
        }

        override fun search(request: SearchRequest): String {
            calls += 1
            return "risposta"
        }
    }

    private class ImmediateProvider : AssistantGatewayProvider {
        override fun get(): AssistantGateway = AssistantGateway { _, _ ->
            AssistantDirective.Speak("risposta")
        }

        override fun search(request: SearchRequest): String = "risposta"
    }

    private class BlockingProvider : AssistantGatewayProvider {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val destroyCallsAtEntry = java.util.concurrent.atomic.AtomicInteger(-1)
        var onEntry: () -> Unit = {}

        override fun get(): AssistantGateway {
            awaitRelease()
            return AssistantGateway { _, _ -> AssistantDirective.Speak("tardiva") }
        }

        override fun search(request: SearchRequest): String {
            awaitRelease()
            return "tardiva"
        }

        private fun awaitRelease() {
            onEntry()
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS)) { "Provider release timed out" }
        }
    }

    private class ControllableSpeechOutput : SpeechOutput {
        data class Request(
            val text: String,
            val onStart: () -> Unit,
            val onComplete: (SpeechResult) -> Unit,
        )

        val requests = mutableListOf<Request>()

        override fun speak(text: String) {
            dispatch(text, { true }, {}, {})
        }

        override fun speakChecked(
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            dispatch(text, { true }, onStart, onComplete)
        }

        override fun speakOwned(
            owner: Any,
            fence: () -> Boolean,
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            dispatch(text, fence, onStart, onComplete)
        }

        private fun dispatch(
            text: String,
            fence: () -> Boolean,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            if (!fence()) {
                onComplete(SpeechResult.STOPPED)
                return
            }
            requests += Request(text, onStart, onComplete)
        }
    }

    private class FakeRecognizerFactory : AndroidSpeechInput.RecognizerFactory {
        val controllers = mutableListOf<FakeRecognizerController>()

        override fun create(): AndroidSpeechInput.RecognizerController =
            FakeRecognizerController().also(controllers::add)
    }

    private class FakeRecognizerController : AndroidSpeechInput.RecognizerController {
        val listeners = mutableListOf<RecognitionListener>()
        var destroyCalls = 0
            private set
        var destroyFailure: RuntimeException? = null

        override fun setRecognitionListener(listener: RecognitionListener) {
            listeners += listener
        }

        override fun startListening(intent: Intent) = Unit

        override fun stopListening() = Unit

        override fun destroy() {
            destroyCalls += 1
            destroyFailure?.let { throw it }
        }
    }

    private fun results(value: String) = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(value))
    }
}
