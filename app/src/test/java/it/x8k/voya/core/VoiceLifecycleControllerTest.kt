package it.x8k.voya.core

import it.x8k.voya.platform.AppDirectiveHandler
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLifecycleControllerTest {
    @Test
    fun publicSnapshotsFollowRealTransitionsAndListenersRunOutsideStateLock() {
        val pending = mutableListOf<Runnable>()
        val fixture = Fixture(ioExecutor = Executor { pending += it })
        val snapshots = Collections.synchronizedList(mutableListOf<VoiceSnapshot>())
        val probeFinished = CountDownLatch(1)
        val listener = VoiceStateListener { snapshot ->
            snapshots += snapshot
            if (snapshot.state == VoiceState.LISTENING && probeFinished.count == 1L) {
                val probe = Thread {
                    fixture.controller.voiceSnapshot()
                    probeFinished.countDown()
                }
                probe.start()
                assertTrue("observer held stateLock", probeFinished.await(5, TimeUnit.SECONDS))
                probe.join(5_000)
            }
        }
        fixture.controller.addVoiceStateListener(listener)

        val token = fixture.controller.onCombadgePressed()!!
        assertEquals(VoiceState.LISTENING, fixture.controller.currentVoiceState())
        fixture.input.commandTranscript("stato")
        assertEquals(VoiceState.PROCESSING, fixture.controller.currentVoiceState())
        pending.removeAt(0).run()
        assertEquals(VoiceState.SPEAKING, fixture.controller.currentVoiceState())

        fixture.output.finishSpeech(SpeechResult.DONE)

        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
        assertNull(fixture.controller.currentSessionToken())
        assertEquals(token, snapshots.first { it.state == VoiceState.LISTENING }.sessionToken)
        assertTrue(snapshots.any { it.state == VoiceState.PROCESSING })
        assertTrue(snapshots.any { it.state == VoiceState.SPEAKING })
        assertEquals(VoiceState.STANDBY, snapshots.last().state)
        assertTrue(snapshots.map { it.version }.zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun staleObserverEventsCannotOverwriteNewerSnapshot() {
        val fixture = Fixture()
        val initialEntered = CountDownLatch(1)
        val releaseInitial = CountDownLatch(1)
        val snapshots = Collections.synchronizedList(mutableListOf<VoiceSnapshot>())
        val listener = VoiceStateListener { snapshot ->
            snapshots += snapshot
            if (snapshot.state == VoiceState.STANDBY && initialEntered.count == 1L) {
                initialEntered.countDown()
                releaseInitial.await(5, TimeUnit.SECONDS)
            }
        }
        val registration = Thread { fixture.controller.addVoiceStateListener(listener) }
        registration.start()
        assertTrue(initialEntered.await(5, TimeUnit.SECONDS))

        val first = fixture.controller.onCombadgePressed()!!
        val second = fixture.controller.onCombadgePressed()!!
        assertEquals(second, fixture.controller.currentSessionToken())
        releaseInitial.countDown()
        registration.join(5_000)

        assertFalse(registration.isAlive)
        assertFalse(snapshots.any { it.sessionToken == first })
        assertEquals(second, snapshots.last().sessionToken)
        assertTrue(snapshots.map { it.version }.zipWithNext().all { (a, b) -> a < b })
    }

    @Test(timeout = 10_000)
    fun listenerCanReenterControllerWithoutDeadlock() {
        val fixture = Fixture()
        val snapshots = mutableListOf<VoiceSnapshot>()
        var reentered = false
        val listener = VoiceStateListener { snapshot ->
            snapshots += snapshot
            if (!reentered && snapshot.state == VoiceState.LISTENING) {
                reentered = true
                fixture.controller.onCombadgePressed()
            }
        }
        fixture.controller.addVoiceStateListener(listener)

        val first = fixture.controller.onCombadgePressed()!!
        val current = fixture.controller.currentSessionToken()

        assertTrue(reentered)
        assertFalse(first == current)
        assertEquals(current, snapshots.last().sessionToken)
        assertTrue(snapshots.map { it.version }.zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun removeVoiceStateListenerStopsFurtherDelivery() {
        val fixture = Fixture()
        val snapshots = mutableListOf<VoiceSnapshot>()
        val listener = VoiceStateListener { snapshots += it }
        fixture.controller.addVoiceStateListener(listener)
        val initialCount = snapshots.size
        assertEquals(1, initialCount)

        fixture.controller.removeVoiceStateListener(listener)
        fixture.controller.onCombadgePressed()

        assertEquals(initialCount, snapshots.size)
    }

    @Test
    fun multipleListenersReceiveTheSameFanOutAndCanBeRemovedIndependently() {
        val fixture = Fixture()
        val firstEvents = mutableListOf<VoiceSnapshot>()
        val secondEvents = mutableListOf<VoiceSnapshot>()
        val firstListener = VoiceStateListener { firstEvents += it }
        val secondListener = VoiceStateListener { secondEvents += it }
        fixture.controller.addVoiceStateListener(firstListener)
        fixture.controller.addVoiceStateListener(secondListener)

        val firstToken = fixture.controller.onCombadgePressed()!!

        assertEquals(firstEvents, secondEvents)
        assertEquals(firstToken, firstEvents.last().sessionToken)
        val firstCount = firstEvents.size
        fixture.controller.removeVoiceStateListener(firstListener)
        val secondToken = fixture.controller.onCombadgePressed()!!

        assertEquals(firstCount, firstEvents.size)
        assertEquals(firstCount + 1, secondEvents.size)
        assertEquals(secondToken, secondEvents.last().sessionToken)
    }

    @Test
    fun naturalDoneClearsHistoryStopsOwnedLeasesAndEmitsOneCleanup() {
        val fixture = Fixture()
        val token = fixture.controller.onTranscript("cerca prima")!!
        assertEquals(2, fixture.history.snapshot(token, ConversationMode.SEARCH).size)
        val inputOwner = fixture.input.activeBargeIn?.owner
        val outputOwner = fixture.output.active?.owner
        assertTrue(inputOwner != null)
        assertTrue(outputOwner != null)

        fixture.output.finishSpeech(SpeechResult.DONE)
        fixture.output.requests.last().onComplete(SpeechResult.DONE)

        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
        assertNull(fixture.controller.currentSessionToken())
        assertTrue(fixture.history.snapshot(token, ConversationMode.SEARCH).isEmpty())
        assertTrue(fixture.input.stoppedOwners.contains(inputOwner))
        assertTrue(fixture.output.stoppedOwners.contains(outputOwner))
        assertEquals(listOf(token), fixture.terminalTokens)
        assertEquals(listOf(VoiceTerminalCause.COMPLETED), fixture.terminalCauses)
    }

    @Test
    fun naturalErrorAlsoConvergesToStandby() {
        val fixture = Fixture()
        val token = fixture.controller.onTranscript("stato")!!

        fixture.output.finishSpeech(SpeechResult.ERROR)

        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
        assertNull(fixture.controller.currentSessionToken())
        assertEquals(listOf(token), fixture.terminalTokens)
        assertEquals(listOf(VoiceTerminalCause.ERROR), fixture.terminalCauses)
    }

    @Test
    fun emptyOrdinaryOutputDoesNotStrandSession() {
        val fixture = Fixture(
            gateway = AssistantGateway { _, _ -> AssistantDirective.Speak("✅") },
        )

        val token = fixture.controller.onTranscript("stato")!!

        assertTrue(fixture.output.requests.isEmpty())
        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
        assertNull(fixture.controller.currentSessionToken())
        assertEquals(listOf(token), fixture.terminalTokens)
    }

    @Test
    fun notificationChunksStayActiveAndFinalDoneMarksReadBeforeCleanup() {
        val fixture = Fixture()
        fixture.store.save(notification(text = (1..80).joinToString(" ") { "parola$it" }))
        val expected = NotificationSpeechFormatter().content(
            fixture.store.latest()!!.notification,
        ).utterances
        assertTrue(expected.size > 1)
        val token = fixture.controller.onTranscript("leggimi la notifica della e-mail")!!

        expected.forEachIndexed { index, _ ->
            assertEquals(index + 1, fixture.output.requests.size)
            if (index < expected.lastIndex) {
                assertFalse(fixture.store.latest()!!.read)
            }
            fixture.output.finishSpeech(SpeechResult.DONE)
            if (index < expected.lastIndex) {
                assertEquals(token, fixture.controller.currentSessionToken())
                assertTrue(fixture.terminalTokens.isEmpty())
                assertFalse(fixture.store.latest()!!.read)
            }
        }

        assertTrue(fixture.store.latest()!!.read)
        assertNull(fixture.controller.currentSessionToken())
        assertEquals(listOf(token), fixture.terminalTokens)
        assertTrue(fixture.events.indexOf("read") < fixture.events.indexOf("cleanup"))
    }

    @Test
    fun notificationErrorConvergesWithoutMarkingRead() {
        val fixture = Fixture()
        fixture.store.save(notification())
        val token = fixture.controller.onTranscript("leggimi la notifica della e-mail")!!

        fixture.output.finishSpeech(SpeechResult.ERROR)

        assertFalse(fixture.store.latest()!!.read)
        assertNull(fixture.controller.currentSessionToken())
        assertEquals(listOf(token), fixture.terminalTokens)
    }

    @Test(timeout = 20_000)
    fun finalNotificationCleanupCannotDeadlockAgainstReplacementPtt() {
        val cancelEntered = CountDownLatch(1)
        val probeCancel = AtomicBoolean(false)
        val fixture = Fixture(
            notificationProcessorFactory = { store, output ->
                val delegate = LocalNotificationCommandProcessor(store = store, output = output)
                object : NotificationCommandProcessor by delegate {
                    override fun cancelPending(fence: () -> Boolean) {
                        if (probeCancel.get()) {
                            cancelEntered.countDown()
                        }
                        delegate.cancelPending(fence)
                    }
                }
            },
        )
        fixture.store.save(notification())
        val first = fixture.controller.onTranscript("leggimi la notifica della e-mail")!!
        val utteranceCount = NotificationSpeechFormatter().content(
            fixture.store.latest()!!.notification,
        ).utterances.size
        assertTrue(utteranceCount > 0)
        repeat(utteranceCount - 1) {
            fixture.output.finishSpeech(SpeechResult.DONE)
        }
        assertEquals(utteranceCount, fixture.output.requests.size)
        val finalCleanupEntered = CountDownLatch(1)
        val releaseFinalCleanup = CountDownLatch(1)
        val pauseFinalCleanup = AtomicBoolean(false)
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        fixture.controller.addVoiceStateListener { snapshot ->
            if (pauseFinalCleanup.get() && snapshot.state == VoiceState.STANDBY) {
                pauseFinalCleanup.set(false)
                finalCleanupEntered.countDown()
                try {
                    check(releaseFinalCleanup.await(5, TimeUnit.SECONDS))
                } catch (error: Throwable) {
                    errors += error
                }
            }
        }
        probeCancel.set(true)
        pauseFinalCleanup.set(true)

        val completion = thread(isDaemon = true, name = "notification-final-done") {
            try {
                fixture.output.finishSpeech(SpeechResult.DONE)
            } catch (error: Throwable) {
                errors += error
            }
        }
        var replacement: Thread? = null
        try {
            val reachedCleanup = finalCleanupEntered.await(5, TimeUnit.SECONDS)
            assertTrue(
                "final cleanup did not reach the probe: state=${fixture.controller.currentVoiceState()}, " +
                    "requests=${fixture.output.requests.size}, active=${fixture.output.active}, errors=$errors",
                reachedCleanup,
            )
            replacement = thread(isDaemon = true, name = "replacement-ptt") {
                try {
                    fixture.controller.onCombadgePressed()
                } catch (error: Throwable) {
                    errors += error
                }
            }
            assertTrue("replacement did not reach cancellation", cancelEntered.await(5, TimeUnit.SECONDS))
        } finally {
            releaseFinalCleanup.countDown()
        }

        completion.join(5_000)
        val replacementThread = checkNotNull(replacement)
        replacementThread.join(5_000)

        assertFalse("final callback deadlocked", completion.isAlive)
        assertFalse("replacement deadlocked", replacementThread.isAlive)
        assertTrue("unexpected thread failure: $errors", errors.isEmpty())
        val second = fixture.controller.currentSessionToken()
        assertNotNull(second)
        assertFalse(first == second)
        assertEquals(VoiceState.LISTENING, fixture.controller.currentVoiceState())
    }

    @Test(timeout = 20_000)
    fun staleCancellationCannotCancelReplacementNotificationBatch() {
        val blockNextCancel = AtomicBoolean(false)
        val cancelEntered = CountDownLatch(1)
        val releaseCancel = CountDownLatch(1)
        val readEvents = Collections.synchronizedList(mutableListOf<String>())
        val fixture = Fixture(
            notificationProcessorFactory = { store, output ->
                val delegate = LocalNotificationCommandProcessor(
                    store = store,
                    output = output,
                    onRead = { readEvents += "read" },
                )
                object : NotificationCommandProcessor by delegate {
                    override fun cancelPending(fence: () -> Boolean) {
                        if (blockNextCancel.compareAndSet(true, false)) {
                            cancelEntered.countDown()
                            check(releaseCancel.await(5, TimeUnit.SECONDS))
                        }
                        delegate.cancelPending(fence)
                    }
                }
            },
        )
        fixture.output.completeOnStop = false
        fixture.store.save(
            notification(text = (1..80).joinToString(" ") { "parola$it" }),
        )
        fixture.controller.onTranscript("leggimi la notifica della e-mail")!!
        val utteranceCount = NotificationSpeechFormatter().content(
            fixture.store.latest()!!.notification,
        ).utterances.size
        assertTrue(utteranceCount > 1)
        blockNextCancel.set(true)

        val staleCleanup = thread(isDaemon = true, name = "stale-notification-cleanup") {
            fixture.controller.interrupt()
        }
        var replacement: CombadgeController.SessionToken? = null
        try {
            assertTrue(cancelEntered.await(5, TimeUnit.SECONDS))
            replacement = fixture.controller.onTranscript("leggimi la notifica della e-mail")
        } finally {
            releaseCancel.countDown()
        }
        staleCleanup.join(5_000)

        assertFalse(staleCleanup.isAlive)
        val replacementToken = checkNotNull(replacement)
        assertEquals(replacementToken, fixture.controller.currentSessionToken())
        assertEquals("replacement batch did not start", 2, fixture.output.requests.size)
        repeat(utteranceCount) {
            fixture.output.finishSpeech(SpeechResult.DONE)
        }

        assertEquals(
            "replacement batch did not dispatch every chunk",
            utteranceCount + 1,
            fixture.output.requests.size,
        )
        assertNull(fixture.controller.currentSessionToken())
        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
        assertTrue(fixture.store.latest()!!.read)
        assertEquals(1, readEvents.size)
        assertEquals(listOf(replacementToken), fixture.terminalTokens)
    }

    @Test
    fun repeatedPttReplacesProcessingTurnAndFencesQueuedGateway() {
        val pending = mutableListOf<Runnable>()
        val fixture = Fixture(ioExecutor = Executor { pending += it })
        val first = fixture.controller.onCombadgePressed()!!
        fixture.input.commandTranscript("stato")
        assertEquals(VoiceState.PROCESSING, fixture.controller.currentVoiceState())

        val second = fixture.controller.onCombadgePressed()!!
        pending.removeAt(0).run()

        assertFalse(first == second)
        assertEquals(second, fixture.controller.currentSessionToken())
        assertEquals(0, fixture.ordinaryCalls)
        fixture.input.commandTranscript("stato")
        pending.removeAt(0).run()
        assertEquals(1, fixture.ordinaryCalls)
    }

    @Test
    fun repeatedPttReplacesSpeakingTurnAndLateDoneCannotCleanReplacement() {
        val fixture = Fixture()
        val first = fixture.controller.onTranscript("stato")!!
        val oldRequest = fixture.output.active!!

        val second = fixture.controller.onCombadgePressed()!!
        oldRequest.onComplete(SpeechResult.DONE)

        assertFalse(first == second)
        assertEquals(second, fixture.controller.currentSessionToken())
        assertTrue(fixture.terminalTokens.isEmpty())
        fixture.input.commandTranscript("stato")
        assertEquals(2, fixture.ordinaryCalls)
    }

    @Test
    fun cleanupDrainsRemainingActionsAfterPlatformFailure() {
        val fixture = Fixture()
        fixture.output.completeOnStop = false
        fixture.controller.onTranscript("stato")
        val inputOwner = fixture.input.activeBargeIn!!.owner
        val outputOwner = fixture.output.active!!.owner
        fixture.input.stopFailure = IllegalStateException("stop failed")

        val failure = org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            fixture.controller.interrupt()
        }

        assertEquals("stop failed", failure.message)
        assertTrue(fixture.input.stoppedOwners.contains(inputOwner))
        assertTrue(fixture.output.stoppedOwners.contains(outputOwner))
        assertNull(fixture.controller.currentSessionToken())
    }

    @Test
    fun pureFenceRejectsLateDoneAndErrorOnOrdinaryLease() {
        assertLateOrdinaryResultFenced(SpeechResult.DONE)
        assertLateOrdinaryResultFenced(SpeechResult.ERROR)
    }

    @Test
    fun nonCommandEmptyAndErrorBargeInOutcomesNeverRestartRecognizer() {
        val nonCommand = Fixture()
        nonCommand.controller.onTranscript("stato")
        nonCommand.input.finalTranscript("testo senza wake word")
        assertEquals(1, nonCommand.input.bargeInStarts)
        assertEquals(0, nonCommand.output.stopCalls)
        nonCommand.output.finishSpeech(SpeechResult.DONE)
        assertEquals(VoiceState.STANDBY, nonCommand.controller.currentVoiceState())

        val empty = Fixture()
        empty.controller.onTranscript("stato")
        empty.input.finalTranscript("")
        assertEquals(1, empty.input.bargeInStarts)
        assertEquals(0, empty.output.stopCalls)
        empty.output.finishSpeech(SpeechResult.DONE)
        assertEquals(VoiceState.STANDBY, empty.controller.currentVoiceState())

        val error = Fixture()
        error.controller.onTranscript("stato")
        error.input.bargeInError()
        assertEquals(1, error.input.bargeInStarts)
        error.output.finishSpeech(SpeechResult.DONE)
        assertEquals(VoiceState.STANDBY, error.controller.currentVoiceState())
    }

    @Test
    fun triggeredEmptyFinalCleansIdleSessionExactlyOnce() {
        val fixture = Fixture()
        val token = triggeredBargeIn(fixture)
        val callback = fixture.input.activeBargeIn!!
        assertTrue(fixture.terminalTokens.isEmpty())

        callback.onTranscript("")
        callback.onTranscript("")

        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
        assertNull(fixture.controller.currentSessionToken())
        assertEquals(listOf(token), fixture.terminalTokens)
    }

    @Test
    fun triggeredErrorCleansIdleSessionExactlyOnce() {
        val fixture = Fixture()
        val token = triggeredBargeIn(fixture)
        val callback = fixture.input.activeBargeIn!!
        assertTrue(fixture.terminalTokens.isEmpty())

        callback.onError()
        callback.onError()

        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
        assertNull(fixture.controller.currentSessionToken())
        assertEquals(listOf(token), fixture.terminalTokens)
    }

    @Test
    fun triggeredNonBlankFinalIsHandledAsCommandNotCleanup() {
        val fixture = Fixture()
        val token = triggeredBargeIn(fixture)
        val callsBefore = fixture.ordinaryCalls

        fixture.input.finalTranscript("domanda successiva")

        assertEquals(token, fixture.controller.currentSessionToken())
        assertEquals(callsBefore + 1, fixture.ordinaryCalls)
        assertEquals(VoiceState.SPEAKING, fixture.controller.currentVoiceState())
        assertTrue(fixture.terminalTokens.isEmpty())
        fixture.output.finishSpeech(SpeechResult.DONE)
        assertEquals(listOf(token), fixture.terminalTokens)
    }

    @Test
    fun confirmationFeedbackReachesStandbyWithoutConsumingConfirmation() {
        assertConfirmationFeedback(
            AssistantDirective.DialPhone("+393331234567"),
            CallChannel.PHONE,
            AppDirectiveHandler.PHONE_CONFIRMATION_FEEDBACK,
        )
        assertConfirmationFeedback(
            AssistantDirective.OpenSignalChat("+393331234567"),
            CallChannel.SIGNAL,
            AppDirectiveHandler.SIGNAL_CONFIRMATION_FEEDBACK,
        )
    }

    private fun assertLateOrdinaryResultFenced(result: SpeechResult) {
        val fixture = Fixture()
        fixture.output.completeOnStop = false
        val first = fixture.controller.onTranscript("stato")!!
        val oldRequest = fixture.output.active!!

        val second = fixture.controller.onCombadgePressed()!!
        oldRequest.onComplete(result)

        assertFalse(first == second)
        assertEquals(second, fixture.controller.currentSessionToken())
        assertEquals(VoiceState.LISTENING, fixture.controller.currentVoiceState())
        assertTrue(fixture.terminalTokens.isEmpty())
    }

    private fun triggeredBargeIn(fixture: Fixture): CombadgeController.SessionToken {
        val token = fixture.controller.onTranscript("stato")!!
        fixture.input.partialTranscript("Computer")
        assertTrue(fixture.output.stopCalls > 0)
        return token
    }

    private fun assertConfirmationFeedback(
        directive: AssistantDirective,
        channel: CallChannel,
        feedback: String,
    ) {
        val registry = CallConfirmationRegistry()
        val requests = mutableListOf<CallRequest>()
        var confirmation: CallConfirmationRegistry.Token? = null
        val notifier = CallRequestNotifier { request ->
            requests += request
            confirmation = registry.issue(request)
        }
        val fixture = Fixture(
            gateway = AssistantGateway { _, _ -> directive },
            directiveHandlerFactory = { output -> AppDirectiveHandler(output, notifier) },
        )

        val token = fixture.controller.onTranscript("stato")!!
        val request = requests.single()
        assertEquals(channel, request.channel)
        assertEquals(listOf(feedback), fixture.output.spoken())
        assertTrue(registry.isCurrent(confirmation!!, request))

        fixture.output.finishSpeech(SpeechResult.DONE)

        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
        assertEquals(listOf(token), fixture.terminalTokens)
        assertTrue(registry.isCurrent(confirmation!!, request))
    }

    private fun notification(
        id: String = "id",
        text: String = "Text",
    ) = IncomingNotification(
        id = id,
        packageName = "example.app",
        appLabel = "Email",
        title = "Title",
        text = text,
        postedAt = 1L,
    )

    private class Fixture(
        gateway: AssistantGateway = AssistantGateway { _, _ -> AssistantDirective.Speak("risposta") },
        ioExecutor: Executor = Executor { it.run() },
        callbackExecutor: Executor = Executor { it.run() },
        notificationExecutor: Executor = Executor { it.run() },
        searchExecutor: Executor = ioExecutor,
        directiveHandlerFactory: ((SpeechOutput) -> DirectiveHandler)? = null,
        notificationProcessorFactory: ((PendingNotificationStore, SpeechOutput) -> NotificationCommandProcessor)? = null,
    ) {
        val input = FakeSpeechInput()
        val output = FakeSpeechOutput()
        val store = InMemoryPendingNotificationStore()
        val history = ConversationHistory()
        val directives = mutableListOf<AssistantDirective>()
        val terminalTokens = mutableListOf<CombadgeController.SessionToken>()
        val terminalCauses = mutableListOf<VoiceTerminalCause>()
        val events = Collections.synchronizedList(mutableListOf<String>())
        var ordinaryCalls = 0
        var searchCalls = 0

        private val provider = object : AssistantGatewayProvider {
            override fun get(): AssistantGateway {
                ordinaryCalls += 1
                return gateway
            }

            override fun search(request: SearchRequest): String {
                searchCalls += 1
                return "risposta ${request.query}"
            }
        }

        val controller = CombadgeController(
            speechInput = input,
            gatewayProvider = provider,
            directiveHandlerFactory = directiveHandlerFactory ?: { speechOutput ->
                DirectiveHandler { directive ->
                    directives += directive
                    if (directive is AssistantDirective.Speak) {
                        speechOutput.speak(directive.text)
                    }
                }
            },
            notificationProcessorFactory = { speechOutput ->
                notificationProcessorFactory?.invoke(store, speechOutput) ?: LocalNotificationCommandProcessor(
                    store = store,
                    output = speechOutput,
                    onRead = { events += "read" },
                )
            },
            speechOutput = output,
            store = store,
            ioExecutor = ioExecutor,
            notificationExecutor = notificationExecutor,
            callbackExecutor = callbackExecutor,
            searchExecutor = searchExecutor,
            conversationHistory = history,
            terminalSessionListener = { token, cause ->
                terminalTokens += token
                terminalCauses += cause
                events += "cleanup"
            },
        )
    }

    private class FakeSpeechInput : SpeechInput {
        data class Call(
            val owner: Any,
            val fence: () -> Boolean,
            val onTranscript: (String) -> Unit,
            val onPartial: (String) -> Unit,
            val onError: () -> Unit,
        )

        val stoppedOwners = mutableListOf<Any>()
        val canceledOwners = mutableListOf<Any>()
        var stopFailure: RuntimeException? = null
        var bargeInStarts = 0
            private set
        var activeCommand: Call? = null
            private set
        var activeBargeIn: Call? = null
            private set

        override fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit) {
            error("Il controller deve usare startOwned")
        }

        override fun startListening(
            onTranscript: (String) -> Unit,
            onPartialTranscript: (String) -> Unit,
            onError: () -> Unit,
        ) {
            error("Il controller deve usare startOwned")
        }

        override fun startOwned(
            owner: Any,
            fence: () -> Boolean,
            onTranscript: (String) -> Unit,
            onError: () -> Unit,
        ) {
            if (!fence()) return
            activeCommand = Call(owner, fence, onTranscript, {}, onError)
        }

        override fun startOwned(
            owner: Any,
            fence: () -> Boolean,
            onTranscript: (String) -> Unit,
            onPartialTranscript: (String) -> Unit,
            onError: () -> Unit,
        ) {
            if (!fence()) return
            bargeInStarts += 1
            activeBargeIn = Call(owner, fence, onTranscript, onPartialTranscript, onError)
        }

        override fun cancelOwned(owner: Any) {
            canceledOwners += owner
            stopOwned(owner)
        }

        override fun stopOwned(owner: Any) {
            stoppedOwners += owner
            stopFailure?.let { throw it }
            if (activeCommand?.owner === owner) activeCommand = null
            if (activeBargeIn?.owner === owner) activeBargeIn = null
        }

        override fun stop() {
            error("Il controller deve usare stopOwned")
        }

        override fun close() = Unit

        fun commandTranscript(value: String) {
            val call = activeCommand
            activeCommand = null
            call?.onTranscript?.invoke(value)
        }

        fun partialTranscript(value: String) {
            activeBargeIn?.onPartial?.invoke(value)
        }

        fun finalTranscript(value: String) {
            val call = activeBargeIn
            activeBargeIn = null
            call?.onTranscript?.invoke(value)
        }

        fun bargeInError() {
            val call = activeBargeIn
            activeBargeIn = null
            call?.onError?.invoke()
        }
    }

    private class FakeSpeechOutput : SpeechOutput {
        data class Request(
            val text: String,
            val owner: Any?,
            val onComplete: (SpeechResult) -> Unit,
        )

        val requests = mutableListOf<Request>()
        val stoppedOwners = mutableListOf<Any>()
        var completeOnStop: Boolean = true
        var stopCalls = 0
            private set
        var active: Request? = null
            private set

        override fun speak(text: String) {
            speakChecked(text, onStart = {}, onComplete = {})
        }

        override fun speakChecked(
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            dispatch(text, null, onStart, onComplete)
        }

        override fun speakOwned(
            owner: Any,
            fence: () -> Boolean,
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            if (!fence()) {
                onComplete(SpeechResult.STOPPED)
                return
            }
            dispatch(text, owner, onStart, onComplete)
        }

        private fun dispatch(
            text: String,
            owner: Any?,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            val previous = active
            active = null
            previous?.onComplete?.invoke(SpeechResult.STOPPED)
            val request = Request(text, owner, onComplete)
            requests += request
            active = request
            onStart()
        }

        override fun stopOwned(owner: Any) {
            stopCalls += 1
            stoppedOwners += owner
            val current = active
            if (current?.owner === owner) {
                active = null
                if (completeOnStop) {
                    current.onComplete(SpeechResult.STOPPED)
                }
            }
        }

        override fun stop() {
            error("Il controller deve usare stopOwned")
        }

        fun spoken(): List<String> = requests.map { it.text }

        fun finishSpeech(result: SpeechResult) {
            val current = active ?: requests.lastOrNull() ?: return
            active = null
            current.onComplete(result)
        }
    }
}
