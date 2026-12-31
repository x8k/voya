package it.x8k.voya.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceWatchdogTest {
    @Test
    fun finalBudgetsAreExplicitAndPositive() {
        val policy = VoiceTimeoutPolicy()

        assertEquals(10_000L, policy.acquisitionMillis)
        assertEquals(5_000L, policy.commandInitialMillis)
        assertEquals(30_000L, policy.commandUtteranceMillis)
        assertEquals(5_000L, policy.commandFinalResultMillis)
        assertEquals(90_000L, policy.remoteProcessingMillis)
        assertEquals(10_000L, policy.localProcessingMillis)
        assertEquals(10_000L, policy.ttsStartMillis)
        assertEquals(30_000L, policy.ttsCompletionMillis)
    }

    @Test
    fun recognizerWithoutCallbacksGivesFeedbackThenStandbyAndFencesLateFinal() {
        val fixture = WatchdogFixture()
        val token = fixture.controller.onCombadgePressed()!!
        val call = fixture.input.activeCommand!!
        val timeout = fixture.scheduler.entry(fixture.policy.commandInitialMillis)

        fixture.scheduler.fire(timeout)

        assertEquals(VoiceState.SPEAKING, fixture.controller.currentVoiceState())
        assertEquals(listOf("Non ho capito. Riprova."), fixture.output.requests.map { it.text })
        fixture.input.lateCommandTranscript(call, "stato")
        assertEquals(0, fixture.chatCalls)

        fixture.output.finishActive(SpeechResult.DONE)
        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
        assertNull(fixture.controller.currentSessionToken())
        assertEquals(listOf(token), fixture.terminal)
    }

    @Test
    fun bargeInInputFailureDoesNotRestartRecognitionOrKillValidTts() {
        val fixture = WatchdogFixture()
        fixture.controller.onTranscript("stato")
        val request = fixture.output.active!!
        fixture.output.start(request)
        val starts = fixture.input.bargeInCalls.size

        fixture.input.bargeInError()

        assertEquals(starts, fixture.input.bargeInCalls.size)
        assertEquals(VoiceState.SPEAKING, fixture.controller.currentVoiceState())
        assertEquals(request, fixture.output.active)
        fixture.output.finish(request, SpeechResult.DONE)
        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
    }

    @Test
    fun enginePendingTimeoutReleasesOwnedOutputAndLateStartIsHarmless() {
        val fixture = WatchdogFixture()
        fixture.controller.onTranscript("stato")
        val request = fixture.output.active!!
        val owner = request.owner!!
        val timeout = fixture.scheduler.entry(fixture.policy.ttsStartMillis)

        fixture.scheduler.fire(timeout)

        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
        assertTrue(fixture.output.stoppedOwners.contains(owner))
        assertEquals(1, fixture.terminal.size)
        assertEquals(listOf(VoiceTerminalCause.TIMEOUT), fixture.terminalCauses)

        val replacement = fixture.controller.onCombadgePressed()!!
        fixture.scheduler.fire(timeout)
        fixture.output.start(request)
        fixture.output.finish(request, SpeechResult.DONE)
        assertEquals(replacement, fixture.controller.currentSessionToken())
        assertEquals(1, fixture.terminal.size)
    }

    @Test
    fun onStartWithoutDoneUsesFreshCompletionBudgetAndReachesStandby() {
        val fixture = WatchdogFixture()
        fixture.controller.onTranscript("stato")
        val request = fixture.output.active!!
        val startTimeout = fixture.scheduler.entry(fixture.policy.ttsStartMillis)
        fixture.output.start(request)
        val timeout = fixture.scheduler.entry(fixture.policy.ttsCompletionMillis)

        assertTrue(startTimeout.cancelled)
        fixture.scheduler.fire(startTimeout)
        assertEquals(VoiceState.SPEAKING, fixture.controller.currentVoiceState())
        assertFalse(timeout.cancelled)
        fixture.scheduler.fire(timeout)

        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
        assertTrue(fixture.output.stoppedOwners.contains(request.owner))
        assertNull(fixture.controller.currentSessionToken())
        assertEquals(1, fixture.terminal.size)
        assertEquals(listOf(VoiceTerminalCause.TIMEOUT), fixture.terminalCauses)
        assertTrue(fixture.input.canceledOwners.contains(fixture.input.bargeInCalls.single().owner))
    }

    @Test
    fun finalDoneWinsAndCancelledTimeoutCannotCleanupReplacement() {
        val fixture = WatchdogFixture()
        fixture.controller.onTranscript("stato")
        val request = fixture.output.active!!
        fixture.output.start(request)
        val timeout = fixture.scheduler.entry(fixture.policy.ttsCompletionMillis)

        fixture.output.finish(request, SpeechResult.DONE)
        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
        val replacement = fixture.controller.onCombadgePressed()!!
        fixture.scheduler.fire(timeout)

        assertEquals(replacement, fixture.controller.currentSessionToken())
        assertEquals(1, fixture.terminal.size)
    }

    @Test
    fun timeoutWinsAndLateFinalCannotCleanupReplacement() {
        val fixture = WatchdogFixture()
        val oldToken = fixture.controller.onTranscript("stato")!!
        val request = fixture.output.active!!
        fixture.output.start(request)
        val timeout = fixture.scheduler.entry(fixture.policy.ttsCompletionMillis)

        fixture.scheduler.fire(timeout)
        assertNull(fixture.controller.currentSessionToken())
        val replacement = fixture.controller.onCombadgePressed()!!
        assertNotEquals(oldToken, replacement)
        fixture.output.finish(request, SpeechResult.DONE)
        fixture.scheduler.fire(timeout)

        assertEquals(replacement, fixture.controller.currentSessionToken())
        assertEquals(1, fixture.terminal.size)
    }

    @Test
    fun processingTimeoutUsesChatFallbackAndFencesQueuedLateDirective() {
        val callbacks = QueuedWatchdogExecutor()
        val fixture = WatchdogFixture(callbackExecutor = callbacks)
        fixture.controller.onTranscript("stato")
        assertEquals(1, fixture.chatCalls)
        val timeout = fixture.scheduler.entry(fixture.policy.remoteProcessingMillis)

        fixture.scheduler.fire(timeout)
        callbacks.runAll()

        assertEquals(1, fixture.chatCalls)
        assertEquals(
            listOf("Il servizio Mistral non è raggiungibile."),
            fixture.output.requests.map { it.text },
        )
        fixture.output.finishActive(SpeechResult.DONE)
        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
    }

    @Test
    fun processingTimeoutKeepsOneSearchPostAndSearchFallback() {
        val callbacks = QueuedWatchdogExecutor()
        val fixture = WatchdogFixture(callbackExecutor = callbacks)
        fixture.controller.onTranscript("cerca meteo a Milano")
        assertEquals(1, fixture.searchCalls)
        val timeout = fixture.scheduler.entry(fixture.policy.remoteProcessingMillis)

        fixture.scheduler.fire(timeout)
        callbacks.runAll()

        assertEquals(1, fixture.searchCalls)
        assertEquals(0, fixture.chatCalls)
        assertEquals(
            listOf("Il servizio di ricerca Mistral non è raggiungibile."),
            fixture.output.requests.map { it.text },
        )
    }

    @Test
    fun staleProcessingTimeoutAndResultAreIsolatedFromReplacement() {
        val callbacks = QueuedWatchdogExecutor()
        val fixture = WatchdogFixture(callbackExecutor = callbacks)
        fixture.controller.onTranscript("stato")
        val oldTimeout = fixture.scheduler.entry(fixture.policy.remoteProcessingMillis)
        val replacement = fixture.controller.onCombadgePressed()!!

        fixture.scheduler.fire(oldTimeout)
        callbacks.runAll()

        assertEquals(replacement, fixture.controller.currentSessionToken())
        assertEquals(1, fixture.chatCalls)
        assertTrue(fixture.output.requests.isEmpty())
        assertTrue(fixture.terminal.isEmpty())
    }

    @Test
    fun longNotificationReadRearmsPerChunkWithoutIntermediateMarkOrCleanup() {
        val fixture = WatchdogFixture()
        fixture.store.save(
            IncomingNotification(
                id = "mail-id",
                packageName = "example.mail",
                title = "Long message",
                text = (1..80).joinToString(" ") { "parola$it" },
                postedAt = 1L,
                appLabel = "e-mail",
            ),
        )
        val expected = NotificationSpeechFormatter().content(
            fixture.store.latest()!!.notification,
        ).utterances
        assertTrue(expected.size > 1)
        val token = fixture.controller.onTranscript("leggimi la notifica della e-mail")!!

        expected.forEachIndexed { index, _ ->
            val request = fixture.output.requests[index]
            fixture.output.start(request)
            val completion = fixture.scheduler.entry(
                fixture.policy.ttsCompletionMillis,
                index,
            )
            val entriesBeforePartial = fixture.scheduler.entries.size
            fixture.input.partial("testo senza wake word")
            assertEquals(entriesBeforePartial, fixture.scheduler.entries.size)
            assertFalse(completion.cancelled)

            // Each chunk gets almost a full budget. Across chunks the virtual clock exceeds one
            // old fixed deadline, but no individual utterance is cut off.
            fixture.scheduler.advanceBy(fixture.policy.ttsCompletionMillis - 1L)
            assertEquals(token, fixture.controller.currentSessionToken())
            assertFalse(fixture.store.latest()!!.read)
            assertTrue(fixture.terminal.isEmpty())
            fixture.output.finish(request, SpeechResult.DONE)

            if (index < expected.lastIndex) {
                assertEquals(token, fixture.controller.currentSessionToken())
                assertFalse(fixture.store.latest()!!.read)
                assertTrue(fixture.terminal.isEmpty())
                assertEquals(index + 2, fixture.output.requests.size)
            }
        }

        assertTrue(fixture.store.latest()!!.read)
        assertNull(fixture.controller.currentSessionToken())
        assertEquals(listOf(token), fixture.terminal)
        assertTrue(
            fixture.scheduler.entries.count {
                it.delayMillis == fixture.policy.ttsCompletionMillis
            } >= expected.size,
        )
    }

    @Test
    fun initialInputTimeoutStopsOwnedRecognizerWhileFeedbackTtsIsPending() {
        val fixture = WatchdogFixture()
        fixture.controller.onCombadgePressed()
        val call = fixture.input.activeCommand!!
        val inputTimeout = fixture.scheduler.entry(fixture.policy.commandInitialMillis)

        fixture.scheduler.fire(inputTimeout)

        assertTrue(fixture.input.stoppedOwners.contains(call.owner))
        assertTrue(fixture.input.canceledOwners.contains(call.owner))
        val feedback = fixture.output.active
        assertNotNull(feedback)
        assertEquals(VoiceState.SPEAKING, fixture.controller.currentVoiceState())
        fixture.input.lateCommandTranscript(call, "stato")
        assertEquals(0, fixture.chatCalls)

        val ttsTimeout = fixture.scheduler.entry(fixture.policy.ttsStartMillis)
        fixture.scheduler.fire(ttsTimeout)
        assertTrue(fixture.output.stoppedOwners.contains(feedback!!.owner))
        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
    }

    @Test
    fun longSpeechUsesAbsoluteUtteranceBudgetAndTimeoutStopsExactOwner() {
        val fixture = WatchdogFixture()
        fixture.controller.onCombadgePressed()
        val call = fixture.input.activeCommand!!

        fixture.scheduler.advanceBy(60L)
        fixture.input.commandPartial("prime parole")
        fixture.scheduler.advanceBy(600L)
        fixture.input.beginning()
        fixture.input.commandPartial("altre parole")
        fixture.scheduler.advanceBy(300L)

        // At 960 ms the short initial budget is long past, but the real utterance which
        // started at 60 ms still has 100 ms of its absolute 1_000 ms budget.
        assertEquals(VoiceState.LISTENING, fixture.controller.currentVoiceState())
        val timeout = fixture.scheduler.entries.firstOrNull {
            it.delayMillis == fixture.policy.commandUtteranceMillis
        }
        assertNotNull(timeout)
        assertEquals(1_060L, timeout!!.dueTimeMillis)

        fixture.scheduler.advanceBy(100L)
        assertTrue(fixture.input.stoppedOwners.contains(call.owner))
        assertTrue(fixture.input.canceledOwners.contains(call.owner))
        assertNotNull(fixture.output.active)
        fixture.input.lateCommandTranscript(call, "stato")
        assertEquals(0, fixture.chatCalls)
        fixture.output.finishActive(SpeechResult.DONE)
        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
    }

    @Test
    fun finalResultTimeoutStopsOwnedRecognizerAndPreservesLateFinalFence() {
        val fixture = WatchdogFixture()
        fixture.controller.onCombadgePressed()
        val call = fixture.input.activeCommand!!
        fixture.input.beginning()
        fixture.input.end()
        val timeout = fixture.scheduler.entries.firstOrNull {
            it.delayMillis == fixture.policy.commandFinalResultMillis
        }
        assertNotNull(timeout)

        fixture.scheduler.fire(timeout!!)

        assertTrue(fixture.input.stoppedOwners.contains(call.owner))
        assertTrue(fixture.input.canceledOwners.contains(call.owner))
        assertNotNull(fixture.output.active)
        fixture.input.lateCommandTranscript(call, "stato")
        assertEquals(0, fixture.chatCalls)
        fixture.output.finishActive(SpeechResult.DONE)
        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
    }

    @Test
    fun triggeredBargeInHasAbsoluteWatchdogAndCancelsExactRecognizer() {
        val fixture = WatchdogFixture()
        fixture.controller.onTranscript("stato")
        fixture.output.start(fixture.output.active!!)
        val call = fixture.input.activeBargeIn!!

        fixture.input.partial("Computer")
        val timeout = fixture.scheduler.entry(fixture.policy.commandUtteranceMillis)
        fixture.input.partial("Computer ancora")
        assertEquals(
            1,
            fixture.scheduler.entries.count {
                it.delayMillis == fixture.policy.commandUtteranceMillis
            },
        )

        fixture.scheduler.fire(timeout)

        assertTrue(fixture.input.canceledOwners.contains(call.owner))
        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
        assertNull(fixture.controller.currentSessionToken())
        assertEquals(listOf(VoiceTerminalCause.TIMEOUT), fixture.terminalCauses)
    }

    @Test
    fun notificationBatchNeverRestartsRecognizerAfterFinalOrError() {
        listOf(false, true).forEach { failWithError ->
            val fixture = WatchdogFixture()
            fixture.store.save(
                IncomingNotification(
                    id = "mail-id",
                    packageName = "example.mail",
                    title = "Long message",
                    text = (1..80).joinToString(" ") { "parola$it" },
                    postedAt = 1L,
                    appLabel = "e-mail",
                ),
            )
            val expected = NotificationSpeechFormatter().content(
                fixture.store.latest()!!.notification,
            ).utterances
            assertTrue(expected.size > 1)
            fixture.controller.onTranscript("leggimi la notifica della e-mail")

            expected.indices.forEach { index ->
                val request = fixture.output.requests[index]
                fixture.output.start(request)
                if (index == 0) {
                    if (failWithError) {
                        fixture.input.bargeInError()
                    } else {
                        fixture.input.bargeInTranscript("testo senza wake word")
                    }
                }
                assertEquals("error=$failWithError chunk=$index", 1, fixture.input.bargeInCalls.size)
                fixture.output.finish(request, SpeechResult.DONE)
            }

            assertTrue(fixture.store.latest()!!.read)
            assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
            assertEquals(listOf(VoiceTerminalCause.COMPLETED), fixture.terminalCauses)
        }
    }

    @Test
    fun notificationBatchSurvivesBargeInCancelFailure() {
        listOf(false, true).forEach { permanent ->
            val fixture = WatchdogFixture()
            fixture.store.save(
                IncomingNotification(
                    id = "mail-id-$permanent",
                    packageName = "example.mail",
                    title = "Long message",
                    text = (1..80).joinToString(" ") { "parola$it" },
                    postedAt = 1L,
                    appLabel = "e-mail",
                ),
            )
            val expected = NotificationSpeechFormatter().content(
                fixture.store.latest()!!.notification,
            ).utterances
            assertTrue(expected.size > 1)
            val token = fixture.controller.onTranscript(
                "leggimi la notifica della e-mail",
            )!!
            val first = fixture.output.requests[0]
            fixture.output.start(first)
            val call = fixture.input.activeBargeIn!!
            if (permanent) {
                fixture.input.cancelFailure = IllegalStateException("permanent cancel failure")
            } else {
                fixture.input.cancelFailuresBeforeSuccess = 1
            }

            fixture.input.bargeInError()

            assertEquals(VoiceState.SPEAKING, fixture.controller.currentVoiceState())
            assertEquals(token, fixture.controller.currentSessionToken())
            assertEquals(first, fixture.output.active)
            assertTrue(fixture.terminal.isEmpty())
            assertTrue(fixture.output.stoppedOwners.none { it === first.owner })
            assertEquals(2, fixture.input.canceledOwners.count { it === call.owner })
            assertEquals(
                if (permanent) 0 else 1,
                fixture.input.stoppedOwners.count { it === call.owner },
            )
            assertEquals(permanent, fixture.controller.hasPendingCleanup(token))
            val recognizerStarts = fixture.input.bargeInCalls.size

            expected.indices.forEach { index ->
                val request = fixture.output.requests[index]
                if (index > 0) {
                    fixture.output.start(request)
                }
                assertEquals(recognizerStarts, fixture.input.bargeInCalls.size)
                fixture.output.finish(request, SpeechResult.DONE)
            }

            assertTrue(fixture.store.latest()!!.read)
            assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
            assertEquals(listOf(VoiceTerminalCause.COMPLETED), fixture.terminalCauses)
            assertEquals(permanent, fixture.controller.hasPendingCleanup(token))
            if (permanent) {
                fixture.input.cancelFailure = null
                fixture.controller.stop()
                assertFalse(fixture.controller.hasPendingCleanup(token))
            }
        }
    }

    @Test
    fun processingTimeoutClearsSearchHistoryBeforeAutomaticFollowUp() {
        val worker = QueuedWatchdogExecutor()
        val fixture = WatchdogFixture(searchExecutor = worker)
        val requests = mutableListOf<SearchRequest>()
        fixture.searchHandler = { request ->
            requests += request
            if (requests.size == 1) {
                fixture.scheduler.fire(
                    fixture.scheduler.entry(fixture.policy.remoteProcessingMillis),
                )
            }
            "risposta ${request.query}"
        }
        val token = fixture.controller.onTranscript("cerca seconda")!!
        fixture.history.append(
            token,
            ConversationMode.SEARCH,
            ConversationTurn(ConversationRole.USER, "vecchia query"),
            ConversationTurn(ConversationRole.ASSISTANT, "vecchia risposta"),
        )

        worker.runAll()

        assertEquals(2, requests[0].history.size)
        assertTrue(fixture.history.snapshot(token, ConversationMode.SEARCH).isEmpty())
        assertTrue(fixture.output.requests.none { it.text == "risposta seconda" })
        val fallback = fixture.output.active!!
        assertEquals("Il servizio di ricerca Mistral non è raggiungibile.", fallback.text)

        fixture.output.start(fallback)
        fixture.input.partial("Computer")
        fixture.input.bargeInTranscript("cerca nuova")
        worker.runAll()

        assertEquals(2, requests.size)
        assertTrue(requests[1].history.isEmpty())
        assertTrue(requests[1].history.none {
            it.text == "vecchia query" || it.text == "vecchia risposta"
        })
    }

    @Test
    fun processingBudgetStartsWhenQueuedWorkerActuallyExecutes() {
        val worker = QueuedWatchdogExecutor()
        val fixture = WatchdogFixture(ioExecutor = worker)
        var executedAt = -1L
        fixture.chatHandler = {
            executedAt = fixture.scheduler.currentTimeMillis
            AssistantDirective.Speak("risposta valida")
        }
        fixture.controller.onTranscript("stato")

        fixture.scheduler.advanceBy(120_000L)
        worker.runAll()

        assertEquals(1, fixture.chatCalls)
        val timeout = fixture.scheduler.entries.first {
            it.delayMillis == fixture.policy.remoteProcessingMillis
        }
        assertEquals(fixture.policy.remoteProcessingMillis, timeout.dueTimeMillis - executedAt)
        assertEquals(listOf("risposta valida"), fixture.output.requests.map { it.text })
    }

    @Test
    fun remoteTimeoutCancelsInFlightScopeAndFencesLateAnswer() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val scope = RecordingRequestScope { release.countDown() }
        val provider = object : AssistantGatewayProvider {
            override fun newRequestScope(): AssistantRequestScope = scope

            override fun get(): AssistantGateway = AssistantGateway { _, _ ->
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                AssistantDirective.Speak("risposta tardiva")
            }
        }
        val worker = Executors.newSingleThreadExecutor()
        val fixture = WatchdogFixture(ioExecutor = worker, providerOverride = provider)
        try {
            fixture.controller.onTranscript("stato")
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val timeout = fixture.scheduler.entry(fixture.policy.remoteProcessingMillis)

            fixture.scheduler.fire(timeout)

            assertEquals(1, scope.cancelCalls)
            assertEquals(1, scope.runCalls)
            release.countDown()
            worker.shutdown()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            worker.shutdownNow()
        }
        assertTrue(fixture.output.requests.none { it.text == "risposta tardiva" })
    }

    @Test
    fun defaultLongSpeechSurvivesFormer15SecondCutAndEndStartsFinalBudget() {
        val fixture = WatchdogFixture(policy = VoiceTimeoutPolicy())
        fixture.controller.onCombadgePressed()
        val call = fixture.input.activeCommand!!

        fixture.scheduler.advanceBy(4_000L)
        fixture.input.beginning()
        fixture.scheduler.advanceBy(11_000L)
        assertEquals(VoiceState.LISTENING, fixture.controller.currentVoiceState())
        fixture.input.commandPartial("ancora in ascolto")
        fixture.scheduler.advanceBy(5_000L)
        fixture.input.commandPartial("ultime parole")
        fixture.input.end()

        val utterance = fixture.scheduler.entries.first {
            it.delayMillis == fixture.policy.commandUtteranceMillis
        }
        val finalResult = fixture.scheduler.entries.last {
            it.delayMillis == fixture.policy.commandFinalResultMillis
        }
        assertEquals(34_000L, utterance.dueTimeMillis)
        assertEquals(25_000L, finalResult.dueTimeMillis)
        fixture.scheduler.advanceBy(4_999L)
        assertEquals(VoiceState.LISTENING, fixture.controller.currentVoiceState())

        fixture.scheduler.advanceBy(1L)
        assertTrue(fixture.input.stoppedOwners.contains(call.owner))
        assertTrue(fixture.input.canceledOwners.contains(call.owner))
        assertNotNull(fixture.output.active)
        fixture.input.lateCommandTranscript(call, "stato")
        assertEquals(0, fixture.chatCalls)
        fixture.output.finishActive(SpeechResult.DONE)
        assertEquals(VoiceState.STANDBY, fixture.controller.currentVoiceState())
    }

    @Test
    fun localNotificationProcessingUsesSeparateShortBudget() {
        val fixture = WatchdogFixture()

        fixture.controller.onTranscript("leggimi le notifiche attive")

        val timeout = fixture.scheduler.entries.firstOrNull {
            it.delayMillis == fixture.policy.localProcessingMillis
        }
        assertNotNull(timeout)
        assertEquals(
            fixture.policy.localProcessingMillis,
            timeout!!.dueTimeMillis - fixture.scheduler.currentTimeMillis,
        )
        assertNotNull(fixture.output.active)
    }
}

private class RecordingRequestScope(
    private val onCancel: () -> Unit = {},
) : AssistantRequestScope {
    var runCalls = 0
        private set
    var cancelCalls = 0
        private set

    override fun <T> run(block: () -> T): T {
        runCalls += 1
        return block()
    }

    override fun cancel() {
        cancelCalls += 1
        onCancel()
    }
}

internal val directWatchdogExecutor = Executor { it.run() }

internal class QueuedWatchdogExecutor : Executor {
    private val tasks = mutableListOf<Runnable>()

    override fun execute(command: Runnable) {
        tasks += command
    }

    fun runAll() {
        while (tasks.isNotEmpty()) {
            tasks.removeAt(0).run()
        }
    }
}

internal class WatchdogFixture(
    ioExecutor: Executor = directWatchdogExecutor,
    searchExecutor: Executor = ioExecutor,
    notificationExecutor: Executor = directWatchdogExecutor,
    callbackExecutor: Executor = directWatchdogExecutor,
    val policy: VoiceTimeoutPolicy = VoiceTimeoutPolicy(
        acquisitionMillis = 50L,
        ttsStartMillis = 300L,
        ttsCompletionMillis = 400L,
        commandInitialMillis = 100L,
        commandUtteranceMillis = 1_000L,
        commandFinalResultMillis = 200L,
        remoteProcessingMillis = 2_000L,
        localProcessingMillis = 150L,
    ),
    providerOverride: AssistantGatewayProvider? = null,
) {
    val scheduler = ManualTimeoutScheduler()
    val input = FakeWatchdogInput()
    val output = FakeWatchdogOutput()
    val store = InMemoryPendingNotificationStore()
    val history = ConversationHistory()
    val terminal = mutableListOf<CombadgeController.SessionToken>()
    val terminalCauses = mutableListOf<VoiceTerminalCause>()
    var chatCalls = 0
        private set
    var searchCalls = 0
        private set
    var chatHandler: (String) -> AssistantDirective = { AssistantDirective.Speak("risposta") }
    var searchHandler: (SearchRequest) -> String = { "risposta ${it.query}" }

    private val provider = providerOverride ?: object : AssistantGatewayProvider {
        override fun get(): AssistantGateway = AssistantGateway { command, _ ->
            chatCalls += 1
            chatHandler(command)
        }

        override fun search(request: SearchRequest): String {
            searchCalls += 1
            return searchHandler(request)
        }
    }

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
            LocalNotificationCommandProcessor(store, speechOutput)
        },
        speechOutput = output,
        store = store,
        ioExecutor = ioExecutor,
        notificationExecutor = notificationExecutor,
        callbackExecutor = callbackExecutor,
        searchExecutor = searchExecutor,
        conversationHistory = history,
        scheduler = scheduler,
        timeoutPolicy = policy,
        terminalSessionListener = { token, cause ->
            terminal += token
            terminalCauses += cause
        },
    )
}

internal class FakeWatchdogInput : SpeechInput {
    data class Call(
        val owner: Any,
        val fence: () -> Boolean,
        val onTranscript: (String) -> Unit,
        val onPartial: (String) -> Unit,
        val onError: () -> Unit,
        val onBeginning: () -> Unit = {},
        val onEnd: () -> Unit = {},
    )

    val commandCalls = mutableListOf<Call>()
    val bargeInCalls = mutableListOf<Call>()
    val stoppedOwners = mutableListOf<Any>()
    val canceledOwners = mutableListOf<Any>()
    var activeCommand: Call? = null
        private set
    var activeBargeIn: Call? = null
        private set
    var cancelFailure: RuntimeException? = null
    var cancelFailuresBeforeSuccess = 0

    override fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit) {
        error("Watchdog tests use owned input")
    }

    override fun startOwned(
        owner: Any,
        fence: () -> Boolean,
        onTranscript: (String) -> Unit,
        onError: () -> Unit,
    ) {
        if (!fence()) return
        val call = Call(owner, fence, onTranscript, {}, onError)
        commandCalls += call
        activeCommand = call
    }

    override fun startOwned(
        owner: Any,
        fence: () -> Boolean,
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onError: () -> Unit,
    ) {
        if (!fence()) return
        val call = Call(owner, fence, onTranscript, onPartialTranscript, onError)
        bargeInCalls += call
        activeBargeIn = call
    }

    override fun startOwned(
        owner: Any,
        fence: () -> Boolean,
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onError: () -> Unit,
        onBeginningOfSpeech: () -> Unit,
        onEndOfSpeech: () -> Unit,
    ) {
        if (!fence()) return
        val call = Call(
            owner,
            fence,
            onTranscript,
            onPartialTranscript,
            onError,
            onBeginningOfSpeech,
            onEndOfSpeech,
        )
        commandCalls += call
        activeCommand = call
    }

    override fun cancelOwned(owner: Any) {
        canceledOwners += owner
        cancelFailure?.let { throw it }
        if (cancelFailuresBeforeSuccess > 0) {
            cancelFailuresBeforeSuccess -= 1
            throw IllegalStateException("transient recognizer cancel failure")
        }
        stopOwned(owner)
    }

    override fun stopOwned(owner: Any) {
        stoppedOwners += owner
        if (activeCommand?.owner === owner) activeCommand = null
        if (activeBargeIn?.owner === owner) activeBargeIn = null
    }

    override fun stop() {
        error("Watchdog tests use owner-scoped stop")
    }

    override fun close() = Unit

    fun lateCommandTranscript(call: Call, value: String) {
        call.onTranscript(value)
    }

    fun beginning() {
        activeCommand?.onBeginning?.invoke()
    }

    fun end() {
        activeCommand?.onEnd?.invoke()
    }

    fun commandPartial(value: String) {
        activeCommand?.onPartial?.invoke(value)
    }

    fun bargeInTranscript(value: String) {
        val call = activeBargeIn ?: return
        activeBargeIn = null
        call.onTranscript(value)
    }

    fun bargeInError() {
        val call = activeBargeIn ?: bargeInCalls.lastOrNull() ?: return
        activeBargeIn = null
        call.onError()
    }

    fun partial(value: String) {
        activeBargeIn?.onPartial?.invoke(value)
    }
}

internal class FakeWatchdogOutput : SpeechOutput {
    data class Request(
        val text: String,
        val owner: Any?,
        val fence: () -> Boolean,
        val onStart: () -> Unit,
        val onComplete: (SpeechResult) -> Unit,
    )

    val requests = mutableListOf<Request>()
    val stoppedOwners = mutableListOf<Any>()
    var active: Request? = null
        private set
    var completeOnStop = false

    override fun speak(text: String) {
        dispatch(text, null, { true }, {}, {})
    }

    override fun speakChecked(
        text: String,
        onStart: () -> Unit,
        onComplete: (SpeechResult) -> Unit,
    ) {
        dispatch(text, null, { true }, onStart, onComplete)
    }

    override fun speakOwned(
        owner: Any,
        fence: () -> Boolean,
        text: String,
        onStart: () -> Unit,
        onComplete: (SpeechResult) -> Unit,
    ) {
        dispatch(text, owner, fence, onStart, onComplete)
    }

    override fun speakSanitizedOwned(
        owner: Any,
        fence: () -> Boolean,
        text: String,
        onStart: () -> Unit,
        onComplete: (SpeechResult) -> Unit,
    ) {
        dispatch(text, owner, fence, onStart, onComplete)
    }

    private fun dispatch(
        text: String,
        owner: Any?,
        fence: () -> Boolean,
        onStart: () -> Unit,
        onComplete: (SpeechResult) -> Unit,
    ) {
        if (!fence()) {
            onComplete(SpeechResult.STOPPED)
            return
        }
        val request = Request(text, owner, fence, onStart, onComplete)
        requests += request
        active = request
    }

    override fun stopOwned(owner: Any) {
        stoppedOwners += owner
        val request = active?.takeIf { it.owner === owner } ?: return
        active = null
        if (completeOnStop) {
            request.onComplete(SpeechResult.STOPPED)
        }
    }

    override fun stop() {
        error("Watchdog tests use owner-scoped stop")
    }

    fun start(request: Request) {
        request.onStart()
    }

    fun finishActive(result: SpeechResult) {
        val request = active ?: requests.lastOrNull() ?: return
        finish(request, result)
    }

    fun finish(request: Request, result: SpeechResult) {
        if (active === request) {
            active = null
        }
        request.onComplete(result)
    }
}
