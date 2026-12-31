package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class CombadgeControllerNotificationTest {
    private val directExecutor = Executor { it.run() }
    private val store = InMemoryPendingNotificationStore()
    private val events = Collections.synchronizedList(mutableListOf<String>())
    private val terminalSessions =
        Collections.synchronizedList(mutableListOf<CombadgeController.SessionToken>())
    private val speechInput = FakeSpeechInput(events)
    private val speechOutput = FakeSpeechOutput(events)
    private var providerCalls = 0
    private var gatewayCalls = 0
    private lateinit var controller: CombadgeController

    @Before
    fun setUp() {
        controller = createController { token, _ -> terminalSessions += token }
    }

    private fun createController(
        notificationProcessorFactory: (SpeechOutput) -> NotificationCommandProcessor = { output ->
            LocalNotificationCommandProcessor(store, output)
        },
        ioExecutor: Executor = directExecutor,
        notificationExecutor: Executor = directExecutor,
        callbackExecutor: Executor = directExecutor,
        terminalSessionListener: (CombadgeController.SessionToken, VoiceTerminalCause) -> Unit = { _, _ -> },
    ): CombadgeController = CombadgeController(
        speechInput = speechInput,
        gatewayProvider = AssistantGatewayProvider {
            providerCalls += 1
            AssistantGateway { _, _ ->
                gatewayCalls += 1
                AssistantDirective.Speak("gateway")
            }
        },
        directiveHandlerFactory = { output ->
            DirectiveHandler { directive ->
                if (directive is AssistantDirective.Speak) {
                    output.speak(directive.text)
                }
            }
        },
        notificationProcessorFactory = notificationProcessorFactory,
        speechOutput = speechOutput,
        store = store,
        ioExecutor = ioExecutor,
        notificationExecutor = notificationExecutor,
        callbackExecutor = callbackExecutor,
        terminalSessionListener = terminalSessionListener,
    )

    @Test
    fun activeListIsLocalSequentialAndDoesNotMarkRead() {
        (1..4).forEach {
            store.save(notification("id$it", appLabel = "App$it", title = "Title$it"))
        }

        controller.onTranscript("leggimi le notifiche attive")
        repeat(3) { speechOutput.completeLast(SpeechResult.DONE) }

        assertEquals(0, providerCalls)
        assertEquals(0, gatewayCalls)
        assertEquals(
            listOf("App4. Title4", "App3. Title3", "App2. Title2"),
            speechOutput.spoken(),
        )
        assertTrue(store.active().none { it.read })
    }

    @Test
    fun uniqueReadIsLocalAndMarksOnlyAfterFinalDone() {
        store.save(notification("id", text = (1..80).joinToString(" ") { "parola$it" }))
        val expected = NotificationSpeechFormatter().content(store.latest()!!.notification).utterances
        assertTrue(expected.size > 1)

        controller.onTranscript("leggimi la notifica della e-mail")
        expected.forEachIndexed { index, _ ->
            assertEquals(index + 1, speechOutput.requests.size)
            if (index < expected.lastIndex) {
                assertFalse(store.latest()?.read == true)
            }
            speechOutput.completeLast(SpeechResult.DONE)
        }

        assertEquals(0, providerCalls)
        assertEquals(0, gatewayCalls)
        assertEquals(expected, speechOutput.spoken())
        assertTrue(store.latest()?.read == true)
    }

    @Test
    fun longUnbrokenReadSurvivesControllerSanitizationAndMarksAfterFinalDone() {
        val text = "x".repeat(5_000)
        store.save(notification("id", text = text))
        val expected = NotificationSpeechFormatter().content(store.latest()!!.notification).utterances

        controller.onTranscript("leggimi la notifica della e-mail")
        expected.forEach { speechOutput.completeLast(SpeechResult.DONE) }

        assertEquals(0, providerCalls)
        assertEquals(0, gatewayCalls)
        assertEquals(expected, speechOutput.spoken())
        assertTrue(speechOutput.spoken().joinToString("").contains(text))
        assertTrue(store.latest()?.read == true)
    }

    @Test
    fun fixedPointContentIsNotDroppedBeforeMarking() {
        val appLabel = "A".repeat(262)
        store.save(
            IncomingNotification(
                id = "id",
                packageName = "example.app",
                appLabel = appLabel,
                title = "",
                text = "www .example.com",
                postedAt = 1L,
            ),
        )
        val expected = NotificationSpeechFormatter().content(store.latest()!!.notification).utterances
        assertEquals(listOf("$appLabel."), expected)

        controller.onTranscript("leggimi la notifica di example")

        assertEquals(expected, speechOutput.spoken())
        assertFalse(store.latest()?.read == true)
        speechOutput.completeLast(SpeechResult.DONE)
        assertEquals(expected, speechOutput.spoken())
        assertTrue(store.latest()?.read == true)
    }

    @Test
    fun artificialChunkBoundaryDoesNotChangePlannedContent() {
        store.save(
            notification(
                id = "id",
                appLabel = "pkg",
                title = "",
                text = "One. Two. Three. # heading",
            ),
        )
        val expected = NotificationSpeechFormatter().content(store.latest()!!.notification).utterances
        assertEquals(listOf("pkg. One.", "Two. Three.", "# heading"), expected)

        controller.onTranscript("leggimi la notifica di pkg")
        expected.forEachIndexed { index, _ ->
            speechOutput.completeLast(SpeechResult.DONE)
            if (index < expected.lastIndex) {
                assertFalse(store.latest()?.read == true)
            }
        }

        assertEquals(expected, speechOutput.spoken())
        assertTrue(store.latest()?.read == true)
    }

    @Test
    fun missingMatchIsTerminalWithoutBargeInAndRequiresFreshPtt() {
        controller.onCombadgePressed()
        val first = controller.currentSessionToken()
        speechInput.commandTranscript("leggimi la notifica di missing")

        assertEquals(listOf(LocalNotificationCommandProcessor.TERMINAL_MESSAGE), speechOutput.spoken())
        assertEquals(0, speechInput.bargeInStarts)
        assertEquals(0, providerCalls)
        assertNotNull(controller.currentSessionToken())

        speechOutput.completeLast(SpeechResult.DONE)

        assertNull(controller.currentSessionToken())
        assertFalse(controller.stopSession(first!!))
        speechInput.finalTranscript("Computer chiama 0212345678")
        assertEquals(0, gatewayCalls)
        val second = controller.onCombadgePressed()
        assertNotNull(second)
        assertNotEquals(first, second)
    }

    @Test
    fun ambiguousMatchUsesSameTerminalContract() {
        store.save(notification("first", appLabel = "Signal"))
        store.save(notification("second", appLabel = "Signal"))

        controller.onTranscript("leggimi la notifica di Signal")
        speechOutput.completeLast(SpeechResult.DONE)

        assertEquals(listOf(LocalNotificationCommandProcessor.TERMINAL_MESSAGE), speechOutput.spoken())
        assertEquals(0, speechInput.bargeInStarts)
        assertEquals(0, providerCalls)
        assertNull(controller.currentSessionToken())
        assertTrue(store.active().none { it.read })
    }

    @Test
    fun incompleteContentIsTerminalAndNeverMarkedRead() {
        val raw = "[[x](u)](u) Hello, +39 333." + " A".repeat(50_000)
        store.save(notification("id", text = raw))

        controller.onTranscript("leggimi la notifica della e-mail")

        assertEquals(
            listOf(LocalNotificationCommandProcessor.UNREADABLE_TERMINAL_MESSAGE),
            speechOutput.spoken(),
        )
        assertEquals(0, speechInput.bargeInStarts)
        assertEquals(0, providerCalls)
        assertEquals(0, gatewayCalls)
        assertFalse(store.latest()?.read == true)
        assertNotNull(controller.currentSessionToken())

        speechOutput.completeLast(SpeechResult.DONE)

        assertNull(controller.currentSessionToken())
        assertFalse(store.latest()?.read == true)
        assertEquals(
            listOf(LocalNotificationCommandProcessor.UNREADABLE_TERMINAL_MESSAGE),
            speechOutput.spoken(),
        )
    }

    @Test
    fun lossyUniqueContentCannotBeSpokenAsCompleteOrMarkedRead() {
        assertLossyContentTerminal("**", "✅", ":)")
    }

    @Test
    fun emptyAfterCleanupUsesTheSameTerminalContract() {
        assertLossyContentTerminal("✅", "", "✅")
    }

    @Test
    fun unicodeNumericCategoriesCanBeReadAndMarked() {
        listOf("²", "Ⅳ").forEach { value ->
            store.save(notification("id", appLabel = value, title = "", text = value))
            val initialRequestCount = speechOutput.requests.size

            controller.onTranscript("leggimi la notifica di example app")

            assertEquals(initialRequestCount + 1, speechOutput.requests.size)
            assertEquals(value, speechOutput.spoken().last())
            speechOutput.completeLast(SpeechResult.DONE)
            assertTrue(store.latest()?.read == true)
        }
        assertEquals(0, providerCalls)
        assertEquals(0, gatewayCalls)
    }

    private fun assertLossyContentTerminal(appLabel: String, title: String, text: String) {
        store.save(notification("id", appLabel = appLabel, title = title, text = text))

        controller.onTranscript("leggimi la notifica di example app")

        assertEquals(
            listOf(LocalNotificationCommandProcessor.UNREADABLE_TERMINAL_MESSAGE),
            speechOutput.spoken(),
        )
        assertEquals(0, speechInput.bargeInStarts)
        assertEquals(0, providerCalls)
        assertEquals(0, gatewayCalls)
        assertFalse(store.latest()?.read == true)
        assertNotNull(controller.currentSessionToken())

        speechOutput.completeLast(SpeechResult.DONE)

        assertNull(controller.currentSessionToken())
        assertFalse(store.latest()?.read == true)
        assertEquals(
            listOf(LocalNotificationCommandProcessor.UNREADABLE_TERMINAL_MESSAGE),
            speechOutput.spoken(),
        )
    }

    @Test
    fun crossFieldMarkupCannotDeleteContentBeforeMarking() {
        store.save(notification("id", appLabel = "A", title = "<", text = "B>"))
        val expected = NotificationSpeechFormatter().content(store.latest()!!.notification).utterances
        assertEquals("A. <. B>", expected.joinToString(" "))

        controller.onTranscript("leggimi la notifica di example app")

        expected.forEachIndexed { index, _ ->
            assertEquals(index + 1, speechOutput.requests.size)
            if (index < expected.lastIndex) {
                assertFalse(store.latest()?.read == true)
            }
            speechOutput.completeLast(SpeechResult.DONE)
        }
        assertEquals(expected, speechOutput.spoken())
        assertTrue(store.latest()?.read == true)
        assertEquals(0, providerCalls)
        assertEquals(0, gatewayCalls)
    }

    @Test(timeout = 10_000)
    fun millionUnmatchedDelimitersFormatWithinTimeout() {
        val raw = "[".repeat(1_000_000)
        store.save(
            IncomingNotification(
                id = "id",
                packageName = "example.app",
                appLabel = "",
                title = "",
                text = raw,
                postedAt = 1L,
            ),
        )

        controller.onTranscript("leggimi la notifica di example")

        assertEquals(listOf("example.app."), speechOutput.spoken())
        speechOutput.completeLast(SpeechResult.DONE)
        assertEquals(listOf("example.app.", raw.take(279)), speechOutput.spoken())
        assertFalse(store.latest()?.read == true)
        assertEquals(0, providerCalls)
        assertEquals(0, gatewayCalls)
    }

    @Test
    fun stalePreparedPlanCannotPublishIntoFreshPtt() {
        store.save(notification("id"))
        val notificationPending = mutableListOf<Runnable>()
        val gatewayPending = mutableListOf<Runnable>()
        val localController = createController(
            ioExecutor = Executor { command -> gatewayPending += command },
            notificationExecutor = Executor { command -> notificationPending += command },
        )
        localController.onTranscript("leggimi la notifica della e-mail")
        assertEquals(1, notificationPending.size)
        assertTrue(speechOutput.spoken().isEmpty())

        val second = localController.onCombadgePressed()
        notificationPending.removeAt(0).run()

        assertNotNull(second)
        assertEquals(second, localController.currentSessionToken())
        assertTrue(speechOutput.spoken().isEmpty())
        assertFalse(store.latest()?.read == true)

        speechInput.commandTranscript("chiama 0212345678")
        assertEquals(1, gatewayPending.size)
        gatewayPending.removeAt(0).run()
        assertEquals(listOf("gateway"), speechOutput.spoken())
        assertEquals(1, gatewayCalls)
    }

    @Test
    fun formattingDoesNotBlockCallerInterruptOrGateway() {
        val formattingEntered = CountDownLatch(1)
        val releaseFormatting = CountDownLatch(1)
        val processorFactory: (SpeechOutput) -> NotificationCommandProcessor = { output ->
            val delegate = LocalNotificationCommandProcessor(store, output)
            object : NotificationCommandProcessor by delegate {
                override fun format(
                    preparation: NotificationPreparation,
                    fence: () -> Boolean,
                ): NotificationSpeechPlan {
                    formattingEntered.countDown()
                    check(releaseFormatting.await(5, TimeUnit.SECONDS))
                    return delegate.format(preparation, fence)
                }
            }
        }
        val executor = Executors.newSingleThreadExecutor()
        val localController = createController(
            notificationProcessorFactory = processorFactory,
            notificationExecutor = executor,
        )
        store.save(notification("id"))
        val callerReturned = CountDownLatch(1)
        val command = thread {
            localController.onTranscript("leggimi la notifica della e-mail")
            callerReturned.countDown()
        }
        var interruptThread: Thread? = null
        try {
            assertTrue("Caller waited for formatting", callerReturned.await(5, TimeUnit.SECONDS))
            assertTrue(formattingEntered.await(5, TimeUnit.SECONDS))
            val interruptReturned = CountDownLatch(1)
            interruptThread = thread {
                localController.interrupt()
                interruptReturned.countDown()
            }
            assertTrue(
                "Interrupt waited for formatting",
                interruptReturned.await(5, TimeUnit.SECONDS),
            )

            localController.onTranscript("chiama 0212345678")
            assertEquals(1, gatewayCalls)
            assertEquals(listOf("gateway"), speechOutput.spoken())
        } finally {
            releaseFormatting.countDown()
            command.join(5_000)
            interruptThread?.join(5_000)
            executor.shutdownNow()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }

        assertFalse(command.isAlive)
        assertEquals(listOf("gateway"), speechOutput.spoken())
        assertNotNull(localController.currentSessionToken())
        assertFalse(store.latest()?.read == true)
    }

    @Test
    fun terminalCommandsFenceTextBeforeQueuedWorkRuns() {
        val pending = mutableListOf<Runnable>()
        val localController = createController(
            ioExecutor = Executor { command -> pending += command },
            notificationExecutor = Executor { command -> pending += command },
        )
        val commands = listOf(
            "non leggimi le notifiche attive",
            "leggimi la notifica di missing",
        )

        commands.forEachIndexed { index, command ->
            localController.onTranscript(command)
            assertEquals(index + 1, speechOutput.requests.size)
            assertNull(localController.onTranscript("chiama 0212345678"))
            assertTrue(pending.isEmpty())
            speechOutput.completeLast(SpeechResult.DONE)
            assertNull(localController.currentSessionToken())
            if (index < commands.lastIndex) {
                assertNotNull(localController.onCombadgePressed())
            }
        }

        assertEquals(List(commands.size) { LocalNotificationCommandProcessor.TERMINAL_MESSAGE },
            speechOutput.spoken(),
        )
        assertEquals(0, providerCalls)
        assertEquals(0, gatewayCalls)
    }

    @Test
    fun preparationCannotSubstituteNotificationMatchedLater() {
        store.save(notification("A", text = "Private A"))
        val pending = mutableListOf<Runnable>()
        val localController = createController(
            notificationExecutor = Executor { command -> pending += command },
        )
        localController.onTranscript("leggimi la notifica della e-mail")
        assertEquals(1, pending.size)
        store.remove("A")
        store.save(notification("B", text = "Private B"))

        pending.removeAt(0).run()

        assertEquals(
            listOf(LocalNotificationCommandProcessor.TERMINAL_MESSAGE),
            speechOutput.spoken(),
        )
        assertTrue(speechOutput.spoken().none { it.contains("Private") })
        speechOutput.completeLast(SpeechResult.DONE)
        assertEquals("B", store.latest()?.notification?.id)
        assertFalse(store.latest()?.read == true)
        assertNull(localController.currentSessionToken())
    }

    @Test
    fun nonterminalVoiceReadRetiresInitiatingInputLease() {
        store.save(notification("id"))
        controller.onCombadgePressed()
        events.clear()
        speechInput.commandTranscript("leggimi le notifiche attive")
        assertTrue(speechOutput.spoken().isNotEmpty())
        assertTrue(
            "Initiating command lease was stopped during handoff: $events",
            events.none { it == "inputStop" },
        )
        events.clear()

        controller.interrupt()

        assertEquals(listOf("inputStop", "outputStop"), events)
    }

    @Test
    fun malformedNotificationPhraseFailsClosedWithoutGateway() {
        controller.onTranscript("non leggimi le notifiche attive")
        speechOutput.completeLast(SpeechResult.DONE)

        assertEquals(listOf(LocalNotificationCommandProcessor.TERMINAL_MESSAGE), speechOutput.spoken())
        assertEquals(0, providerCalls)
        assertEquals(0, gatewayCalls)
        assertNull(controller.currentSessionToken())
    }

    @Test
    fun freshPttDuringTerminalFeedbackOwnsTheNewSession() {
        controller.onTranscript("leggimi la notifica di missing")
        val first = controller.currentSessionToken()

        val second = controller.onCombadgePressed()
        speechOutput.completeLast(SpeechResult.DONE)

        assertNotNull(second)
        assertNotEquals(first, second)
        assertEquals(second, controller.currentSessionToken())
    }

    @Test
    fun textInputCannotBypassFreshPtt() {
        controller.onTranscript("leggimi la notifica di missing")
        speechOutput.completeLast(SpeechResult.DONE)

        assertNull(controller.onTranscript("chiama 0212345678"))

        assertEquals(0, providerCalls)
        assertEquals(0, gatewayCalls)
        assertNull(controller.currentSessionToken())

        assertNotNull(controller.onCombadgePressed())
        speechInput.commandTranscript("chiama 0212345678")
        assertEquals(1, providerCalls)
        assertEquals(1, gatewayCalls)
    }

    @Test
    fun interruptDuringChunksStopsAudioAndPreventsMarking() {
        store.save(notification("id", text = (1..80).joinToString(" ") { "parola$it" }))
        controller.onTranscript("leggimi la notifica della e-mail")

        controller.interrupt()
        speechOutput.completeLast(SpeechResult.DONE)

        assertTrue(speechOutput.stopCalls > 0)
        assertEquals(1, speechOutput.requests.size)
        assertFalse(store.latest()?.read == true)
        assertEquals(0, providerCalls)
    }

    @Test
    fun processorCancelDoesNotHoldStateLock() {
        val cancelEntered = CountDownLatch(1)
        val releaseCancel = CountDownLatch(1)
        val probeFinished = CountDownLatch(1)
        val processorFactory: (SpeechOutput) -> NotificationCommandProcessor = { output ->
            val delegate = LocalNotificationCommandProcessor(store, output)
            object : NotificationCommandProcessor by delegate {
                override fun cancelPending(fence: () -> Boolean) {
                    cancelEntered.countDown()
                    check(releaseCancel.await(5, TimeUnit.SECONDS))
                    delegate.cancelPending(fence)
                }
            }
        }
        val localController = createController(notificationProcessorFactory = processorFactory)
        val command = Thread { localController.onTranscript("leggimi le notifiche attive") }
        command.start()
        assertTrue(cancelEntered.await(5, TimeUnit.SECONDS))
        val probe = Thread {
            localController.currentSessionToken()
            probeFinished.countDown()
        }
        probe.start()

        try {
            assertTrue("cancelPending held stateLock", probeFinished.await(5, TimeUnit.SECONDS))
        } finally {
            releaseCancel.countDown()
            command.join(5_000)
            probe.join(5_000)
        }
        assertFalse(command.isAlive)
        assertFalse(probe.isAlive)
    }

    @Test
    fun staleChunkCannotUseReplacementSessionWhileCancelIsPending() {
        store.save(notification("id", text = (1..80).joinToString(" ") { "parola$it" }))
        val expected = NotificationSpeechFormatter().content(store.latest()!!.notification).utterances
        assertTrue(expected.size > 1)
        val blockCancel = AtomicBoolean(false)
        val cancelEntered = CountDownLatch(1)
        val releaseCancel = CountDownLatch(1)
        val processorFactory: (SpeechOutput) -> NotificationCommandProcessor = { output ->
            val delegate = LocalNotificationCommandProcessor(store, output)
            object : NotificationCommandProcessor by delegate {
                override fun cancelPending(fence: () -> Boolean) {
                    if (blockCancel.get()) {
                        cancelEntered.countDown()
                        check(releaseCancel.await(5, TimeUnit.SECONDS))
                    }
                    delegate.cancelPending(fence)
                }
            }
        }
        val localController = createController(notificationProcessorFactory = processorFactory)
        speechOutput.stopCompletesActive = false
        localController.onTranscript("leggimi la notifica della e-mail")
        assertEquals(1, speechOutput.requests.size)
        blockCancel.set(true)
        val replacement = Thread { localController.onTranscript("chiama 0212345678") }
        replacement.start()
        assertTrue(cancelEntered.await(5, TimeUnit.SECONDS))

        try {
            speechOutput.completeLast(SpeechResult.DONE)
            assertEquals(1, speechOutput.requests.size)
        } finally {
            releaseCancel.countDown()
            replacement.join(5_000)
        }

        assertFalse(replacement.isAlive)
        assertEquals(1, gatewayCalls)
        assertEquals(listOf(expected.first(), "gateway"), speechOutput.spoken())
        assertFalse(store.latest()?.read == true)
    }

    @Test
    fun deferredInterruptStopCannotHitReplacementSession() {
        controller.onCombadgePressed()
        assertDeferredInputStopFenced { controller.interrupt() }
    }

    @Test
    fun staleDeferredStopIsSkippedWhenReplacementPublishedFirst() {
        val replaceOnCancel = AtomicBoolean(false)
        var replacementGeneration = 0
        lateinit var localController: CombadgeController
        val processorFactory: (SpeechOutput) -> NotificationCommandProcessor = { output ->
            val delegate = LocalNotificationCommandProcessor(store, output)
            object : NotificationCommandProcessor by delegate {
                override fun cancelPending(fence: () -> Boolean) {
                    if (replaceOnCancel.compareAndSet(true, false)) {
                        localController.onCombadgePressed()
                        speechInput.commandTranscript("chiama 0212345678")
                        replacementGeneration = speechInput.listeningGeneration
                        return
                    }
                    delegate.cancelPending(fence)
                }
            }
        }
        localController = createController(notificationProcessorFactory = processorFactory)
        localController.onCombadgePressed()
        val initialStopObservations = speechInput.stopObservedGenerations.size
        val initialStoppedTexts = speechOutput.stoppedTexts.size
        replaceOnCancel.set(true)

        localController.interrupt()

        assertEquals(1, gatewayCalls)
        assertTrue(replacementGeneration > 0)
        assertTrue(
            speechInput.stopObservedGenerations.drop(initialStopObservations).all {
                it < replacementGeneration
            },
        )
        assertTrue(speechOutput.stoppedTexts.drop(initialStoppedTexts).none { it == "gateway" })
    }

    @Test
    fun deferredResetStopCannotHitReplacementSession() {
        store.save(notification("id"))
        controller.onTranscript("leggimi le notifiche attive")
        assertDeferredInputStopFenced {
            controller.onTranscript("leggimi le notifiche attive")
        }
    }

    @Test
    fun deferredTerminalInputStopCannotHitReplacementSession() {
        controller.onCombadgePressed()
        assertDeferredInputStopFenced {
            speechInput.commandTranscript("leggimi la notifica di missing")
        }
    }

    @Test
    fun deferredBargeInPartialStopCannotHitReplacementSession() {
        assertDeferredBargeInStopFenced { speechInput.partialTranscript("Computer") }
    }

    @Test
    fun deferredBargeInFinalStopCannotHitReplacementSession() {
        assertDeferredBargeInStopFenced {
            speechInput.finalTranscript("Computer chiama 0212345678")
        }
    }

    @Test
    fun terminalFeedbackStopsInputBeforeTtsAndRejectsLateCommand() {
        controller.onCombadgePressed()
        events.clear()

        speechInput.commandTranscript("leggimi la notifica di missing")

        assertEquals(
            listOf("inputStop", "speak:${LocalNotificationCommandProcessor.TERMINAL_MESSAGE}"),
            events,
        )
        speechInput.commandTranscript("chiama 0212345678")
        assertEquals(0, providerCalls)
        assertEquals(0, gatewayCalls)
        assertEquals(listOf(LocalNotificationCommandProcessor.TERMINAL_MESSAGE), speechOutput.spoken())
    }

    @Test
    fun terminalListenerEmitsExactlyOnceAfterWinningClear() {
        controller.onTranscript("leggimi la notifica di missing")
        val token = requireNotNull(controller.currentSessionToken())

        speechOutput.completeLast(SpeechResult.DONE)
        speechOutput.completeLast(SpeechResult.DONE)

        assertNull(controller.currentSessionToken())
        assertEquals(listOf(token), terminalSessions)
    }

    @Test
    fun newPttSuppressesStaleTerminalListener() {
        controller.onTranscript("leggimi la notifica di missing")
        val first = requireNotNull(controller.currentSessionToken())
        val second = requireNotNull(controller.onCombadgePressed())

        speechOutput.completeLast(SpeechResult.DONE)

        assertNotEquals(first, second)
        assertEquals(second, controller.currentSessionToken())
        assertTrue(terminalSessions.isEmpty())
    }

    @Test
    fun terminalListenerRunsAfterStateLockIsReleased() {
        val probeStarted = CountDownLatch(1)
        val probeFinished = CountDownLatch(1)
        lateinit var localController: CombadgeController
        localController = createController { _, _ ->
            val probe = Thread {
                probeStarted.countDown()
                localController.currentSessionToken()
                probeFinished.countDown()
            }
            probe.start()
            assertTrue(probeStarted.await(5, TimeUnit.SECONDS))
            assertTrue("listener held stateLock", probeFinished.await(5, TimeUnit.SECONDS))
            probe.join(5_000)
        }
        speechOutput.synchronousResult = SpeechResult.DONE
        localController.onTranscript("leggimi la notifica di missing")

        assertTrue(probeFinished.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun ordinaryCommandStillUsesGateway() {
        controller.onTranscript("chiama 0212345678")

        assertEquals(1, providerCalls)
        assertEquals(1, gatewayCalls)
        assertEquals(listOf("gateway"), speechOutput.spoken())
    }

    private fun assertDeferredBargeInStopFenced(oldAction: () -> Unit) {
        store.save(notification("id"))
        controller.onTranscript("leggimi le notifiche attive")
        assertEquals(1, speechInput.bargeInStarts)
        val initialStoppedTexts = speechOutput.stoppedTexts.size
        val gatewayBefore = gatewayCalls
        speechOutput.blockNextStop()
        val oldStopEntered = speechOutput.stopEntered!!
        val oldStopRelease = speechOutput.releaseStop!!
        val oldActionThread = thread { oldAction() }
        assertTrue(oldStopEntered.await(5, TimeUnit.SECONDS))
        val replacementDone = CountDownLatch(1)
        val replacement = thread {
            controller.onCombadgePressed()
            speechInput.commandTranscript("chiama 0212345678")
            replacementDone.countDown()
        }
        assertTrue(
            "replacement waited for an exact-owner stop",
            replacementDone.await(5, TimeUnit.SECONDS),
        )
        oldStopRelease.countDown()
        join(oldActionThread)
        join(replacement)

        assertEquals(gatewayBefore + 1, gatewayCalls)
        assertTrue(speechOutput.stoppedTexts.drop(initialStoppedTexts).none { it == "gateway" })
    }

    private fun assertDeferredInputStopFenced(oldAction: () -> Unit) {
        val initialStopObservations = speechInput.stopObservedGenerations.size
        val initialStoppedTexts = speechOutput.stoppedTexts.size
        val gatewayBefore = gatewayCalls
        speechInput.blockNextStop()
        val oldStopEntered = speechInput.stopEntered!!
        val oldStopRelease = speechInput.releaseStop!!
        val oldActionThread = thread { oldAction() }
        assertTrue(oldStopEntered.await(5, TimeUnit.SECONDS))
        val replacementDone = CountDownLatch(1)
        val replacement = thread {
            controller.onCombadgePressed()
            speechInput.commandTranscript("chiama 0212345678")
            replacementDone.countDown()
        }
        assertTrue(
            "replacement waited for an exact-owner stop",
            replacementDone.await(5, TimeUnit.SECONDS),
        )
        val replacementGeneration = speechInput.listeningGeneration

        oldStopRelease.countDown()
        join(oldActionThread)
        join(replacement)

        assertEquals(gatewayBefore + 1, gatewayCalls)
        assertTrue(
            speechInput.stopObservedGenerations.drop(initialStopObservations).none {
                it >= replacementGeneration
            },
        )
        assertTrue(speechOutput.stoppedTexts.drop(initialStoppedTexts).none { it == "gateway" })
    }

    private fun join(thread: Thread) {
        thread.join(5_000)
        assertFalse("Thread did not finish", thread.isAlive)
    }

    private fun notification(
        id: String,
        appLabel: String = "Email",
        title: String = "Title",
        text: String = "Text",
    ) = IncomingNotification(
        id = id,
        packageName = "example.app",
        appLabel = appLabel,
        title = title,
        text = text,
        postedAt = 1L,
    )

    private class FakeSpeechInput(
        private val events: MutableList<String>,
    ) : SpeechInput {
        @Volatile private var commandCallback: ((String) -> Unit)? = null
        @Volatile private var finalCallback: ((String) -> Unit)? = null
        @Volatile private var partialCallback: ((String) -> Unit)? = null
        @Volatile private var activeOwner: Any? = null
        @Volatile var bargeInStarts = 0
        @Volatile var listeningGeneration = 0
            private set
        val stopObservedGenerations = Collections.synchronizedList(mutableListOf<Int>())
        @Volatile var stopEntered: CountDownLatch? = null
        @Volatile var releaseStop: CountDownLatch? = null

        override fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit) {
            listeningGeneration += 1
            activeOwner = null
            commandCallback = onTranscript
        }

        override fun startListening(
            onTranscript: (String) -> Unit,
            onPartialTranscript: (String) -> Unit,
            onError: () -> Unit,
        ) {
            listeningGeneration += 1
            activeOwner = null
            bargeInStarts += 1
            finalCallback = onTranscript
            partialCallback = onPartialTranscript
        }

        override fun startOwned(
            owner: Any,
            fence: () -> Boolean,
            onTranscript: (String) -> Unit,
            onError: () -> Unit,
        ) {
            if (!fence()) return
            listeningGeneration += 1
            activeOwner = owner
            commandCallback = onTranscript
        }

        override fun startOwned(
            owner: Any,
            fence: () -> Boolean,
            onTranscript: (String) -> Unit,
            onPartialTranscript: (String) -> Unit,
            onError: () -> Unit,
        ) {
            if (!fence()) return
            listeningGeneration += 1
            activeOwner = owner
            bargeInStarts += 1
            finalCallback = onTranscript
            partialCallback = onPartialTranscript
        }

        override fun stopOwned(owner: Any) {
            awaitBlockedStop()
            if (activeOwner === owner) {
                activeOwner = null
                recordStop()
            }
        }

        override fun stop() {
            awaitBlockedStop()
            activeOwner = null
            recordStop()
        }

        private fun awaitBlockedStop() {
            val entered = stopEntered
            if (entered != null) {
                stopEntered = null
                entered.countDown()
                check(releaseStop!!.await(5, TimeUnit.SECONDS))
            }
        }

        private fun recordStop() {
            stopObservedGenerations += listeningGeneration
            events += "inputStop"
        }

        override fun close() = Unit

        fun blockNextStop() {
            stopEntered = CountDownLatch(1)
            releaseStop = CountDownLatch(1)
        }

        fun commandTranscript(value: String) {
            commandCallback?.invoke(value)
        }

        fun finalTranscript(value: String) {
            finalCallback?.invoke(value)
        }

        fun partialTranscript(value: String) {
            partialCallback?.invoke(value)
        }
    }

    private class FakeSpeechOutput(
        private val events: MutableList<String>,
    ) : SpeechOutput {
        data class Request(
            val text: String,
            val onComplete: (SpeechResult) -> Unit,
            val owner: Any? = null,
        )

        val requests = Collections.synchronizedList(mutableListOf<Request>())
        val stoppedTexts = Collections.synchronizedList(mutableListOf<String>())
        @Volatile var stopCalls = 0
        @Volatile var synchronousResult: SpeechResult? = null
        @Volatile var stopCompletesActive = true
        @Volatile var stopEntered: CountDownLatch? = null
        @Volatile var releaseStop: CountDownLatch? = null
        @Volatile private var active: Request? = null

        override fun speak(text: String) {
            speakChecked(text, onStart = {}, onComplete = {})
        }

        override fun speakChecked(
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            dispatch(text, onStart, onComplete, owner = null)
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
            dispatch(text, onStart, onComplete, owner)
        }

        private fun dispatch(
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
            owner: Any?,
        ) {
            active?.onComplete?.invoke(SpeechResult.STOPPED)
            events += "speak:$text"
            val request = Request(text, onComplete, owner)
            requests += request
            active = request
            onStart()
            synchronousResult?.let { result ->
                if (active === request) {
                    active = null
                    onComplete(result)
                }
            }
        }

        override fun stopOwned(owner: Any) {
            awaitBlockedStop()
            val current = active
            if (current != null && current.owner === owner) {
                finishStop(current)
            }
        }

        override fun stop() {
            awaitBlockedStop()
            finishStop(active)
        }

        private fun awaitBlockedStop() {
            val entered = stopEntered
            if (entered != null) {
                stopEntered = null
                entered.countDown()
                check(releaseStop!!.await(5, TimeUnit.SECONDS))
            }
        }

        private fun finishStop(current: Request?) {
            stopCalls += 1
            events += "outputStop"
            if (stopCompletesActive) {
                if (active === current) {
                    active = null
                }
                if (current != null) {
                    stoppedTexts += current.text
                }
                current?.onComplete?.invoke(SpeechResult.STOPPED)
            }
        }

        fun blockNextStop() {
            stopEntered = CountDownLatch(1)
            releaseStop = CountDownLatch(1)
        }

        fun spoken(): List<String> = requests.map(Request::text)

        fun completeLast(result: SpeechResult) {
            val request = requests.last()
            if (active === request) {
                active = null
            }
            request.onComplete(result)
        }
    }
}
