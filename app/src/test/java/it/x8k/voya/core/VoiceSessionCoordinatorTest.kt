package it.x8k.voya.core

import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSessionCoordinatorTest {
    private val fixtures = mutableListOf<CoordinatorFixture>()

    @After
    fun closeFixtures() {
        fixtures.forEach(CoordinatorFixture::close)
        fixtures.clear()
    }

    @Test
    fun latestActivationWinsAndStaleOperationsCannotStopReplacement() {
        val fixture = fixture()
        val firstHost = fixture.host("first")
        val secondHost = fixture.host("second")
        val first = firstHost.activate()!!
        val firstToken = first.sessionToken!!
        val second = secondHost.activate()!!
        val secondToken = second.sessionToken!!

        assertNotEquals(firstToken, secondToken)
        assertEquals(secondToken, fixture.coordinator.controller.currentSessionToken())
        assertFalse(first.interrupt())
        assertFalse(first.detach())
        fixture.scheduler.entries[0].action()
        assertEquals(secondToken, fixture.coordinator.controller.currentSessionToken())

        firstHost.detach()
        assertEquals(secondToken, fixture.coordinator.controller.currentSessionToken())
        assertTrue(secondHost.detach())
        assertNull(fixture.coordinator.controller.currentSessionToken())
        assertEquals(VoiceState.STANDBY, fixture.coordinator.voiceSnapshot().state)
    }

    @Test
    fun nonOwningHostDestroyDoesNotStopActiveTurnButOwningDetachMay() {
        val fixture = fixture()
        val oldHost = fixture.host("old")
        val newHost = fixture.host("new")
        oldHost.activate()!!
        val replacement = newHost.activate()!!
        val replacementToken = replacement.sessionToken!!

        oldHost.detach()

        assertEquals(replacementToken, fixture.coordinator.controller.currentSessionToken())
        assertTrue(replacement.isCurrent())
        newHost.detach()
        assertNull(fixture.coordinator.controller.currentSessionToken())
    }

    @Test
    fun lateHeadsetSuccessIsFencedBeforeAndAfterReplacementSuccess() {
        listOf(true, false).forEach { lateFirst ->
            val fixture = fixture()
            val host = fixture.host("assistant")
            val first = host.activate(VoiceActivationSource.HEADSET)!!
            val second = host.activate(VoiceActivationSource.HEADSET)!!

            if (lateFirst) {
                fixture.acquisition.result(first.requestId, true)
                assertNull(fixture.coordinator.controller.currentSessionToken())
                fixture.acquisition.result(second.requestId, true)
            } else {
                fixture.acquisition.result(second.requestId, true)
                fixture.acquisition.result(first.requestId, true)
            }

            val token = second.sessionToken
            assertNotNull(token)
            assertEquals(token, fixture.coordinator.controller.currentSessionToken())
            assertTrue(second.isCurrent())
            assertFalse(first.isCurrent())
            fixture.acquisition.result(first.requestId, false)
            fixture.acquisition.result(first.requestId, true)
            assertEquals(token, fixture.coordinator.controller.currentSessionToken())
            fixture.close()
        }
    }

    @Test
    fun lateHeadsetFailureIsFencedBeforeAndAfterReplacementSuccess() {
        listOf(true, false).forEach { lateFirst ->
            val fixture = fixture()
            val host = fixture.host("assistant")
            val first = host.activate(VoiceActivationSource.HEADSET)!!
            val second = host.activate(VoiceActivationSource.HEADSET)!!

            if (lateFirst) {
                fixture.acquisition.result(first.requestId, false)
                assertNull(fixture.coordinator.controller.currentSessionToken())
                fixture.acquisition.result(second.requestId, true)
            } else {
                fixture.acquisition.result(second.requestId, true)
                fixture.acquisition.result(first.requestId, false)
            }

            val token = second.sessionToken
            assertNotNull(token)
            assertEquals(token, fixture.coordinator.controller.currentSessionToken())
            assertTrue(second.isCurrent())
            fixture.acquisition.result(first.requestId, true)
            assertEquals(token, fixture.coordinator.controller.currentSessionToken())
            fixture.close()
        }
    }

    @Test
    fun secondHeadsetFailureInvalidatesOldTurnBeforeAcquisitionAndLateSuccessCannotOrphan() {
        val fixture = fixture()
        val host = fixture.host("assistant")
        val first = host.activate(VoiceActivationSource.HEADSET)!!
        fixture.acquisition.result(first.requestId, true)
        val firstToken = first.sessionToken!!
        assertEquals(firstToken, fixture.coordinator.controller.currentSessionToken())

        var tokenAtSecondAcquisition: CombadgeController.SessionToken? = firstToken
        fixture.acquisition.onStart = { requestId ->
            if (requestId == 2L) {
                tokenAtSecondAcquisition = fixture.coordinator.controller.currentSessionToken()
            }
        }
        val second = host.activate(VoiceActivationSource.HEADSET)!!
        assertNull(tokenAtSecondAcquisition)
        assertNull(fixture.coordinator.controller.currentSessionToken())

        fixture.acquisition.result(second.requestId, false)
        assertNull(fixture.coordinator.controller.currentSessionToken())
        assertFalse(second.isCurrent())
        fixture.acquisition.result(first.requestId, true)
        fixture.acquisition.result(first.requestId, false)
        assertNull(fixture.coordinator.controller.currentSessionToken())
        assertNull(fixture.coordinator.activeActivation)
    }

    @Test
    fun duplicateBvraResultAfterSuccessCannotRetireValidTurn() {
        val fixture = fixture()
        val host = fixture.host("assistant")
        val activation = host.activate(VoiceActivationSource.HEADSET)!!
        fixture.acquisition.result(activation.requestId, true)
        val token = activation.sessionToken!!

        fixture.acquisition.result(activation.requestId, false)
        fixture.acquisition.result(activation.requestId, true)

        assertEquals(token, fixture.coordinator.controller.currentSessionToken())
        assertTrue(activation.isCurrent())
    }

    @Test
    fun synchronousNaturalCompletionIsAcceptedForPhoneAndHeadset() {
        listOf(VoiceActivationSource.PHONE, VoiceActivationSource.HEADSET).forEach { source ->
            val fixture = fixture(CoordinatorFixture(synchronousCompletion = true))
            val terminals = mutableListOf<VoiceActivation>()
            val results = mutableListOf<Boolean>()
            val host = fixture.host(
                name = "synchronous-$source",
                onTerminal = { terminals += it },
            )

            val activation = host.activate(source) { _, started ->
                results += started
            }!!
            if (source == VoiceActivationSource.HEADSET) {
                fixture.acquisition.result(activation.requestId, true)
            }

            assertEquals("result for $source", listOf(true), results)
            assertNotNull("token for $source", activation.sessionToken)
            assertTrue("natural terminal for $source", activation.naturalTerminal)
            assertEquals("terminal for $source", listOf(activation), terminals)
            assertEquals(VoiceState.STANDBY, fixture.coordinator.voiceSnapshot().state)
            assertNull(fixture.coordinator.activeActivation)
        }
    }

    @Test
    fun synchronousErrorAndTimeoutPreserveCauseForEverySource() {
        val cases = listOf(
            SpeechResult.ERROR to VoiceTerminalCause.ERROR,
            null to VoiceTerminalCause.TIMEOUT,
        )
        cases.forEach { (speechResult, expectedCause) ->
            VoiceActivationSource.entries.forEach { source ->
                val configured = if (speechResult != null) {
                    CoordinatorFixture(
                        synchronousCompletion = true,
                        synchronousResult = speechResult,
                    )
                } else {
                    CoordinatorFixture(
                        synchronousCompletion = true,
                        schedulerOverride = ImmediateTimeoutScheduler(30_000L),
                        output = FakeCoordinatorSpeechOutput(),
                    )
                }
                val fixture = fixture(configured)
                val terminals = mutableListOf<VoiceActivation>()
                val results = mutableListOf<Boolean>()
                val host = fixture.host(
                    name = "synchronous-$speechResult-$source",
                    onTerminal = { terminals += it },
                )

                val activation = if (source == VoiceActivationSource.TEXT) {
                    host.submitText("stato")
                } else {
                    host.activate(source) { _, started -> results += started }
                }!!
                if (source == VoiceActivationSource.HEADSET) {
                    fixture.acquisition.result(activation.requestId, true)
                }

                assertEquals("cause for $speechResult/$source", expectedCause, activation.terminalCause)
                assertEquals(
                    "snapshot for $speechResult/$source",
                    expectedCause,
                    fixture.coordinator.voiceSnapshot().terminalCause,
                )
                assertTrue("natural for $speechResult/$source", activation.naturalTerminal)
                assertEquals("terminal for $speechResult/$source", listOf(activation), terminals)
                assertNull(fixture.coordinator.activeActivation)
                if (source != VoiceActivationSource.TEXT) {
                    assertEquals("result for $speechResult/$source", listOf(true), results)
                }
            }
        }
    }

    @Test
    fun directTextIsOneShotAndDoesNotAcquireHeadset() {
        val fixture = fixture()
        val host = fixture.host("home")

        val activation = host.submitText("stato")!!

        assertEquals(VoiceActivationSource.TEXT, activation.source)
        assertTrue(fixture.acquisition.starts.isEmpty())
        assertEquals(VoiceState.SPEAKING, fixture.coordinator.voiceSnapshot().state)
        fixture.output.finishSpeech(SpeechResult.DONE)
        assertEquals(VoiceState.STANDBY, fixture.coordinator.voiceSnapshot().state)
        assertNull(fixture.coordinator.activeActivation)
    }

    @Test
    fun directTextReplacementFencesOldHeadsetAndRejectedTextPreservesTerminalFeedback() {
        val replacementFixture = fixture()
        val replacementHost = replacementFixture.host("assistant")
        val headset = replacementHost.activate(VoiceActivationSource.HEADSET)!!
        replacementFixture.acquisition.result(headset.requestId, true)
        val oldToken = headset.sessionToken!!

        val text = replacementHost.submitText("stato")!!
        val textToken = text.sessionToken!!
        assertNotEquals(oldToken, textToken)
        assertEquals(textToken, replacementFixture.coordinator.controller.currentSessionToken())
        replacementFixture.acquisition.result(headset.requestId, true)
        replacementFixture.acquisition.result(headset.requestId, false)
        assertEquals(textToken, replacementFixture.coordinator.controller.currentSessionToken())
        replacementFixture.output.finishSpeech(SpeechResult.DONE)

        val rejectedFixture = fixture()
        val rejectedHost = rejectedFixture.host("home")
        val terminal = rejectedHost.submitText("leggimi la notifica di missing")!!
        val terminalToken = terminal.sessionToken!!
        val requestCount = rejectedFixture.output.requests.size

        assertNull(rejectedHost.submitText("chiama 0212345678"))
        assertEquals(terminalToken, rejectedFixture.coordinator.controller.currentSessionToken())
        assertEquals(requestCount, rejectedFixture.output.requests.size)
        rejectedFixture.output.finishSpeech(SpeechResult.DONE)
        assertEquals(VoiceState.STANDBY, rejectedFixture.coordinator.voiceSnapshot().state)
    }

    @Test
    fun directTextActionFailureCleansPublishedTokenAndRetriesOldOwner() {
        val input = FakeCoordinatorSpeechInput().apply {
            stopFailuresBeforeSuccess = 1
        }
        val fixture = fixture(CoordinatorFixture(input = input))
        val host = fixture.host("assistant")
        val headset = host.activate(VoiceActivationSource.HEADSET)!!
        fixture.acquisition.result(headset.requestId, true)
        val oldOwner = input.activeCommand!!.owner

        val text = host.submitText("stato")

        assertNull(text)
        assertNull(fixture.coordinator.controller.currentSessionToken())
        assertNull(fixture.coordinator.activeActivation)
        assertTrue(headset.finished)
        assertNull(input.activeCommand)
        assertEquals(2, input.stoppedOwners.count { it === oldOwner })
        assertNull(headset.pendingCleanup)
    }

    @Test
    fun directTextPermanentActionFailureKeepsOldOwnerCleanupRetryable() {
        val input = FakeCoordinatorSpeechInput().apply {
            stopFailure = IllegalStateException("old owner stop failed")
        }
        val fixture = fixture(CoordinatorFixture(input = input))
        val host = fixture.host("assistant")
        val headset = host.activate(VoiceActivationSource.HEADSET)!!
        fixture.acquisition.result(headset.requestId, true)

        val text = host.submitText("stato")

        assertNull(text)
        assertNull(fixture.coordinator.controller.currentSessionToken())
        assertNull(fixture.coordinator.activeActivation)
        assertTrue(headset.finished)
        assertNotNull(headset.pendingCleanup)

        input.stopFailure = null
        fixture.coordinator.close()

        assertNull(headset.pendingCleanup)
        assertNull(input.activeCommand)
        assertNull(fixture.coordinator.activeActivation)
    }

    @Test
    fun activationPreStopFailureRetiresPreviousForPhoneAndHeadset() {
        listOf(VoiceActivationSource.PHONE, VoiceActivationSource.HEADSET).forEach { source ->
            val input = FakeCoordinatorSpeechInput().apply {
                stopFailuresBeforeSuccess = 1
            }
            val fixture = fixture(CoordinatorFixture(input = input))
            val firstHost = fixture.host("first-$source")
            val first = firstHost.activate(VoiceActivationSource.HEADSET)!!
            fixture.acquisition.result(first.requestId, true)
            val oldOwner = input.activeCommand!!.owner

            val second = fixture.host("second-$source").activate(source)!!

            assertTrue(first.finished)
            assertTrue(second.finished)
            assertNull(fixture.coordinator.activeActivation)
            assertNull(first.pendingCleanup)
            assertEquals(2, input.stoppedOwners.count { it === oldOwner })
            assertTrue(fixture.acquisition.stops.contains(first.requestId))
            assertEquals(fixture.audioRouter.acquired, fixture.audioRouter.released)
        }
    }

    @Test
    fun activationPermanentPreStopFailureRetainsPreviousCleanupForClose() {
        listOf(VoiceActivationSource.PHONE, VoiceActivationSource.HEADSET).forEach { source ->
            val input = FakeCoordinatorSpeechInput().apply {
                stopFailure = IllegalStateException("previous owner stop failed")
            }
            val fixture = fixture(CoordinatorFixture(input = input))
            val first = fixture.host("first-$source").activate(VoiceActivationSource.HEADSET)!!
            fixture.acquisition.result(first.requestId, true)

            val second = fixture.host("second-$source").activate(source)!!

            assertTrue(first.finished)
            assertTrue(second.finished)
            assertNotNull(first.pendingCleanup)
            assertNull(fixture.coordinator.activeActivation)
            assertTrue(fixture.acquisition.stops.contains(first.requestId))
            assertEquals(fixture.audioRouter.acquired, fixture.audioRouter.released)

            input.stopFailure = null
            fixture.coordinator.close()
            assertNull(first.pendingCleanup)
            assertNull(input.activeCommand)
        }
    }

    @Test
    fun notificationPreparationFailureFailsClosedAndRetriesAbortedOldOwner() {
        val input = FakeCoordinatorSpeechInput().apply {
            stopFailuresBeforeSuccess = 1
        }
        val fixture = preparationFailureFixture(input)
        val host = fixture.host("assistant")
        val headset = host.activate(VoiceActivationSource.HEADSET)!!
        fixture.acquisition.result(headset.requestId, true)
        val oldOwner = input.activeCommand!!.owner

        val text = host.submitText("leggimi le notifiche attive")

        assertNull(text)
        assertTrue(headset.finished)
        assertNull(fixture.coordinator.activeActivation)
        assertNull(fixture.coordinator.controller.currentSessionToken())
        assertEquals(VoiceState.STANDBY, fixture.coordinator.voiceSnapshot().state)
        assertTrue(fixture.output.requests.isEmpty())
        assertEquals(2, input.stoppedOwners.count { it === oldOwner })
        assertNull(headset.pendingCleanup)
    }

    @Test
    fun notificationPreparationPermanentFailureLeavesOldOwnerRetryableThroughClose() {
        val input = FakeCoordinatorSpeechInput().apply {
            stopFailure = IllegalStateException("aborted owner stop failed")
        }
        val fixture = preparationFailureFixture(input)
        val host = fixture.host("assistant")
        val headset = host.activate(VoiceActivationSource.HEADSET)!!
        fixture.acquisition.result(headset.requestId, true)

        val text = host.submitText("leggimi le notifiche attive")

        assertNull(text)
        assertTrue(headset.finished)
        assertNotNull(headset.pendingCleanup)
        assertNull(fixture.coordinator.controller.currentSessionToken())
        assertEquals(VoiceState.STANDBY, fixture.coordinator.voiceSnapshot().state)

        input.stopFailure = null
        fixture.coordinator.close()
        assertNull(headset.pendingCleanup)
        assertNull(input.activeCommand)
    }

    @Test
    fun startupActionFailureCleansPublishedTokenAndFencesLateTranscript() {
        listOf(VoiceActivationSource.PHONE, VoiceActivationSource.HEADSET).forEach { source ->
            var providerCalls = 0
            val fixture = startupFailureFixture { providerCalls += 1 }
            val host = fixture.host("assistant-$source")

            val activation = host.activate(source)!!
            if (source == VoiceActivationSource.HEADSET) {
                fixture.acquisition.result(activation.requestId, true)
            }

            assertTrue(activation.finished)
            assertNotNull(activation.sessionToken)
            assertNull(activation.pendingCleanup)
            assertNull(fixture.coordinator.activeActivation)
            assertNull(fixture.coordinator.controller.currentSessionToken())
            assertNull(fixture.input.activeCommand)

            fixture.input.commandTranscript("stato")
            assertEquals(0, providerCalls)
            assertTrue(fixture.output.requests.isEmpty())
        }
    }

    @Test
    fun startupFailureAfterTokenlessReentrantInterruptCleansExactToken() {
        listOf(VoiceActivationSource.PHONE, VoiceActivationSource.HEADSET).forEach { source ->
            listOf(false, true).forEach { permanent ->
                val input = FakeCoordinatorSpeechInput().apply {
                    if (permanent) {
                        stopFailure = IllegalStateException("startup input stop failed")
                    } else {
                        stopFailuresBeforeSuccess = 1
                    }
                }
                var providerCalls = 0
                val fixture = startupFailureFixture(input) { providerCalls += 1 }
                var publishedToken: CombadgeController.SessionToken? = null
                var interrupted = false
                lateinit var host: VoiceHostRegistration
                host = fixture.host(
                    "assistant-$source-$permanent",
                    onSnapshot = { snapshot ->
                        if (!interrupted && snapshot.state == VoiceState.LISTENING &&
                            snapshot.sessionToken != null
                        ) {
                            interrupted = true
                            publishedToken = snapshot.sessionToken
                            host.currentActivation!!.interrupt()
                        }
                    },
                )

                val activation = host.activate(source)!!
                if (source == VoiceActivationSource.HEADSET) {
                    fixture.acquisition.result(activation.requestId, true)
                }

                val token = publishedToken!!
                val inputOwner = input.commandStartOwners.single()
                assertTrue(interrupted)
                assertTrue(activation.finished)
                assertNull(activation.sessionToken)
                assertNull(fixture.coordinator.activeActivation)
                assertNull(fixture.coordinator.controller.currentSessionToken())
                assertTrue(input.stoppedOwners.any { it === inputOwner })
                assertEquals(
                    permanent,
                    fixture.coordinator.controller.hasPendingCleanup(token),
                )

                input.commandTranscript("stato")
                assertEquals(0, providerCalls)
                assertTrue(fixture.output.requests.isEmpty())

                if (permanent) {
                    input.stopFailure = null
                    fixture.coordinator.close()
                    assertFalse(fixture.coordinator.controller.hasPendingCleanup(token))
                    val attemptsAfterRetry = input.stoppedOwners.size
                    fixture.coordinator.close()
                    assertEquals(attemptsAfterRetry, input.stoppedOwners.size)
                }
            }
        }
    }

    @Test
    fun reentrantReplacementFinishedBeforeTextResumeKeepsTerminalAndEpoch() {
        val callbacks = QueuedCoordinatorExecutor()
        val terminals = mutableListOf<VoiceActivation>()
        lateinit var replacementHost: VoiceHostRegistration
        lateinit var replacement: VoiceActivation
        var reentered = false
        val fixture = fixture(
            CoordinatorFixture(
                callbackExecutor = callbacks,
                onProviderCall = {
                    if (!reentered) {
                        reentered = true
                        replacement = replacementHost.activate(VoiceActivationSource.PHONE)!!
                        replacement.interrupt()
                    }
                },
            ),
        )
        val outerHost = fixture.host("outer")
        replacementHost = fixture.host("replacement", onTerminal = { terminals += it })

        val olderText = outerHost.submitText("stato")

        assertNull(olderText)
        assertTrue(reentered)
        assertTrue(replacement.finished)
        assertEquals(1L, replacement.requestId)
        assertNull(fixture.coordinator.activeActivation)
        assertNull(fixture.coordinator.controller.currentSessionToken())
        callbacks.runAll()
        assertEquals(listOf(replacement), terminals)
    }

    @Test
    fun reentrantProviderFailureCannotStopLiveOrFinishedReplacementToken() {
        listOf(false, true).forEach { interruptBeforeThrow ->
            val callbacks = QueuedCoordinatorExecutor()
            val terminals = mutableListOf<VoiceActivation>()
            lateinit var replacementHost: VoiceHostRegistration
            lateinit var replacement: VoiceActivation
            var reentered = false
            val fixture = fixture(
                CoordinatorFixture(
                    callbackExecutor = callbacks,
                    onProviderCall = {
                        if (!reentered) {
                            reentered = true
                            replacement = replacementHost.activate(VoiceActivationSource.PHONE)!!
                            if (interruptBeforeThrow) {
                                replacement.interrupt()
                            }
                            throw IllegalStateException("provider failed after replacement")
                        }
                    },
                ),
            )
            val outerHost = fixture.host("outer-$interruptBeforeThrow")
            replacementHost = fixture.host(
                "replacement-$interruptBeforeThrow",
                onTerminal = { terminals += it },
            )

            val olderText = outerHost.submitText("stato")

            assertNull(olderText)
            assertTrue(reentered)
            assertEquals(1L, replacement.requestId)
            if (interruptBeforeThrow) {
                assertTrue(replacement.finished)
                assertNull(fixture.coordinator.activeActivation)
                assertNull(fixture.coordinator.controller.currentSessionToken())
            } else {
                assertFalse(replacement.finished)
                assertEquals(replacement, fixture.coordinator.activeActivation)
                assertEquals(
                    replacement.sessionToken,
                    fixture.coordinator.controller.currentSessionToken(),
                )
                assertNotNull(fixture.input.activeCommand)
                assertTrue(fixture.audioRouter.released.isEmpty())
                replacement.interrupt()
            }
            callbacks.runAll()
            assertEquals(listOf(replacement), terminals)
        }
    }

    @Test
    fun recognizerPreparationFailureEmitsErrorAndCleansExactActivation() {
        listOf(VoiceActivationSource.PHONE, VoiceActivationSource.HEADSET).forEach { source ->
            val fixture = preparationFailureFixture(FakeCoordinatorSpeechInput())
            val snapshots = mutableListOf<VoiceSnapshot>()
            val host = fixture.host("assistant-$source", onSnapshot = { snapshots += it })
            val activation = host.activate(source)!!
            if (source == VoiceActivationSource.HEADSET) {
                fixture.acquisition.result(activation.requestId, true)
            }
            val token = activation.sessionToken!!
            val inputOwner = fixture.input.activeCommand!!.owner

            fixture.input.commandTranscript("leggimi le notifiche attive")

            assertTrue(activation.finished)
            assertTrue(activation.naturalTerminal)
            assertEquals(VoiceTerminalCause.ERROR, activation.terminalCause)
            assertNull(fixture.coordinator.activeActivation)
            assertNull(fixture.coordinator.controller.currentSessionToken())
            assertTrue(fixture.input.stoppedOwners.any { it === inputOwner })
            assertEquals(fixture.audioRouter.acquired, fixture.audioRouter.released)
            if (source == VoiceActivationSource.HEADSET) {
                assertTrue(fixture.acquisition.stops.contains(activation.requestId))
            }
            assertEquals(VoiceState.STANDBY, snapshots.last().state)
            assertEquals(VoiceTerminalCause.ERROR, snapshots.last().terminalCause)
            assertTrue(fixture.output.requests.isEmpty())

            val replacement = host.activate(VoiceActivationSource.PHONE)!!
            assertTrue(replacement.isCurrent())
            assertNotNull(fixture.coordinator.controller.currentSessionToken())
            assertNotEquals(token, replacement.sessionToken)
            replacement.interrupt()
        }
    }

    @Test
    fun bargeInFollowUpActionFailureEmitsErrorAndCleansActivation() {
        listOf(VoiceActivationSource.PHONE, VoiceActivationSource.HEADSET).forEach { source ->
            listOf(0, 1, -1).forEach { stopMode ->
                val output = FakeCoordinatorSpeechOutput().apply {
                    when (stopMode) {
                        1 -> stopFailuresBeforeSuccess = 1
                        -1 -> stopFailure = IllegalStateException("permanent output stop failure")
                    }
                }
                val store = InMemoryPendingNotificationStore()
                store.save(
                    IncomingNotification(
                        id = "unread-$source-$stopMode",
                        packageName = "example.mail",
                        title = "Unread",
                        text = "Content",
                        postedAt = 1L,
                        appLabel = "e-mail",
                    ),
                )
                var providerCalls = 0
                var armed = false
                val fixture = processorFixture(
                    store,
                    onProviderCall = { providerCalls += 1 },
                    onCancelPending = { delegate, fence ->
                        if (armed) {
                            armed = false
                            throw IllegalStateException("follow-up cancel failed")
                        }
                        delegate.cancelPending(fence)
                    },
                    output = output,
                )
                val snapshots = mutableListOf<VoiceSnapshot>()
                val terminals = mutableListOf<VoiceActivation>()
                val host = fixture.host(
                    "assistant-$source-$stopMode",
                    onSnapshot = { snapshots += it },
                    onTerminal = { terminals += it },
                )
                val activation = host.activate(source)!!
                if (source == VoiceActivationSource.HEADSET) {
                    fixture.acquisition.result(activation.requestId, true)
                }
                val token = activation.sessionToken!!
                fixture.input.commandTranscript("stato")
                val request = fixture.output.active!!
                val outputOwner = request.owner!!
                assertNotNull(fixture.input.activeBargeIn)
                assertEquals(1, providerCalls)
                armed = true

                fixture.input.bargeInTranscript("Computer stato")

                assertTrue(activation.finished)
                assertTrue(activation.naturalTerminal)
                assertEquals(VoiceTerminalCause.ERROR, activation.terminalCause)
                assertEquals(listOf(activation), terminals)
                assertNull(fixture.coordinator.activeActivation)
                assertNull(fixture.coordinator.controller.currentSessionToken())
                assertNull(fixture.input.activeBargeIn)
                assertTrue(fixture.output.stoppedOwners.any { it === outputOwner })
                assertEquals(fixture.audioRouter.acquired, fixture.audioRouter.released)
                if (source == VoiceActivationSource.HEADSET) {
                    assertTrue(fixture.acquisition.stops.contains(activation.requestId))
                }
                assertEquals(1, providerCalls)
                assertFalse(store.latest()!!.read)
                assertEquals(VoiceState.STANDBY, snapshots.last().state)
                assertEquals(VoiceTerminalCause.ERROR, snapshots.last().terminalCause)
                assertEquals(stopMode == -1, activation.pendingCleanup != null)
                assertEquals(
                    stopMode == -1,
                    fixture.coordinator.controller.hasPendingCleanup(token),
                )

                val replacement = host.activate(VoiceActivationSource.PHONE)!!
                assertTrue(replacement.isCurrent())
                replacement.interrupt()
                if (stopMode == -1) {
                    assertTrue(fixture.coordinator.controller.hasPendingCleanup(token))
                    output.stopFailure = null
                    val attemptsBeforeClose = output.stoppedOwners.size
                    fixture.coordinator.close()
                    assertFalse(fixture.coordinator.controller.hasPendingCleanup(token))
                    assertEquals(attemptsBeforeClose + 1, output.stoppedOwners.size)
                } else {
                    assertFalse(fixture.coordinator.controller.hasPendingCleanup(token))
                }
            }
        }
    }

    @Test
    fun bargeInFollowUpFailureCannotClearReentrantReplacement() {
        listOf(false, true).forEach { finishReplacement ->
            listOf(0, 1, -1).forEach { stopMode ->
                val output = FakeCoordinatorSpeechOutput().apply {
                    when (stopMode) {
                        1 -> stopFailuresBeforeSuccess = 1
                        -1 -> stopFailure = IllegalStateException("permanent output stop failure")
                    }
                }
                val store = InMemoryPendingNotificationStore()
                var providerCalls = 0
                var armed = false
                lateinit var replacementHost: VoiceHostRegistration
                lateinit var replacement: VoiceActivation
                val terminals = mutableListOf<VoiceActivation>()
                val fixture = processorFixture(
                    store,
                    onProviderCall = { providerCalls += 1 },
                    onCancelPending = { delegate, fence ->
                        if (armed) {
                            armed = false
                            replacement = replacementHost.activate(VoiceActivationSource.PHONE)!!
                            if (finishReplacement) {
                                replacement.interrupt()
                            }
                            throw IllegalStateException("follow-up cancel after replacement")
                        }
                        delegate.cancelPending(fence)
                    },
                    output = output,
                )
                val originalHost = fixture.host("original-$finishReplacement-$stopMode")
                replacementHost = fixture.host(
                    "replacement-$finishReplacement-$stopMode",
                    onTerminal = { terminals += it },
                )
                val original = originalHost.activate(VoiceActivationSource.PHONE)!!
                val originalToken = original.sessionToken!!
                fixture.input.commandTranscript("stato")
                assertNotNull(fixture.output.active)
                assertNotNull(fixture.input.activeBargeIn)
                armed = true

                fixture.input.bargeInTranscript("Computer stato")

                assertTrue(original.finished)
                assertEquals(1, providerCalls)
                assertEquals(1, fixture.output.requests.size)
                assertNotEquals(originalToken, replacement.sessionToken)
                assertEquals(2, fixture.audioRouter.acquired.size)
                if (finishReplacement) {
                    assertTrue(replacement.finished)
                    assertNull(fixture.coordinator.activeActivation)
                    assertNull(fixture.coordinator.controller.currentSessionToken())
                    assertEquals(2, fixture.audioRouter.released.size)
                } else {
                    assertFalse(replacement.finished)
                    assertEquals(replacement, fixture.coordinator.activeActivation)
                    assertEquals(
                        replacement.sessionToken,
                        fixture.coordinator.controller.currentSessionToken(),
                    )
                    assertNotNull(fixture.input.activeCommand)
                    assertEquals(1, fixture.audioRouter.released.size)
                    replacement.interrupt()
                    assertEquals(2, fixture.audioRouter.released.size)
                }
                assertEquals(listOf(replacement), terminals)

                if (stopMode == -1) {
                    assertTrue(fixture.coordinator.controller.hasPendingCleanup(originalToken))
                    output.stopFailure = null
                    val attemptsBeforeClose = output.stoppedOwners.size
                    fixture.coordinator.close()
                    assertFalse(fixture.coordinator.controller.hasPendingCleanup(originalToken))
                    assertEquals(attemptsBeforeClose + 1, output.stoppedOwners.size)
                } else {
                    // The previous activation's cleanup plan already retried a transient stop.
                    assertFalse(fixture.coordinator.controller.hasPendingCleanup(originalToken))
                }
            }
        }
    }

    @Test
    fun tokenlessTextOutputCleanupIsRetriedBySecondClose() {
        val output = FakeCoordinatorSpeechOutput().apply {
            speakFailure = IllegalStateException("speak failed")
            stopFailure = IllegalStateException("output stop failed")
        }
        val publishedTokens = mutableListOf<CombadgeController.SessionToken>()
        var providerCalls = 0
        lateinit var currentFixture: CoordinatorFixture
        currentFixture = fixture(
            CoordinatorFixture(
                output = output,
                onProviderCall = {
                    providerCalls += 1
                    publishedTokens += currentFixture.coordinator.controller.currentSessionToken()!!
                },
            ),
        )
        val host = currentFixture.host("assistant")

        val text = host.submitText("stato")

        assertNull(text)
        val token = publishedTokens.single()
        assertNull(currentFixture.coordinator.activeActivation)
        assertNull(currentFixture.coordinator.controller.currentSessionToken())
        assertTrue(currentFixture.coordinator.controller.hasPendingCleanup(token))
        currentFixture.input.commandTranscript("stato")
        assertEquals(1, providerCalls)

        currentFixture.coordinator.close()
        assertTrue(currentFixture.coordinator.controller.hasPendingCleanup(token))
        val attemptsBeforeSecondClose = output.stoppedOwners.size
        assertTrue(attemptsBeforeSecondClose >= 4)

        output.stopFailure = null
        currentFixture.coordinator.close()

        assertFalse(currentFixture.coordinator.controller.hasPendingCleanup(token))
        assertEquals(attemptsBeforeSecondClose + 1, output.stoppedOwners.size)
        assertEquals(1, providerCalls)
    }

    @Test
    fun snapshotsAreForwardedThroughRealControllerTransitions() {
        val fixture = fixture()
        val states = mutableListOf<VoiceState>()
        val host = fixture.host("observer", onSnapshot = { states += it.state })

        host.activate()!!
        fixture.input.commandTranscript("stato")
        assertEquals(VoiceState.SPEAKING, fixture.coordinator.voiceSnapshot().state)
        fixture.output.finishSpeech(SpeechResult.DONE)

        assertTrue(states.contains(VoiceState.LISTENING))
        assertTrue(states.contains(VoiceState.PROCESSING))
        assertTrue(states.contains(VoiceState.SPEAKING))
        assertEquals(VoiceState.STANDBY, states.last())
    }

    @Test
    fun staleAcquisitionBackstopCannotStopReplacementEvenWhenCancellationIsIgnored() {
        val fixture = fixture()
        val firstHost = fixture.host("first")
        val secondHost = fixture.host("second")
        firstHost.activate(VoiceActivationSource.HEADSET)!!
        val firstTimeout = fixture.scheduler.entries.single()
        val second = secondHost.activate(VoiceActivationSource.HEADSET)!!
        val secondTimeout = fixture.scheduler.entries.last()

        firstTimeout.action()
        assertTrue(second.isCurrent())
        assertNull(fixture.coordinator.controller.currentSessionToken())

        fixture.acquisition.result(second.requestId, true)
        val token = second.sessionToken!!
        // Success retires the acquisition timer; a cancelled/stale fire is still harmless.
        secondTimeout.action()
        firstTimeout.action()
        assertEquals(token, fixture.coordinator.controller.currentSessionToken())
        assertTrue(second.isCurrent())
    }

    @Test
    fun acquisitionBackstopFencesLateBvraResultAndReleasesOnlyItsRequest() {
        val fixture = fixture()
        val host = fixture.host("assistant")
        val activation = host.activate(VoiceActivationSource.HEADSET)!!
        val timeout = fixture.scheduler.entries.single()

        fixture.scheduler.advanceBy(VoiceTimeoutPolicy.DEFAULT_ACQUISITION_MILLIS)

        assertFalse(activation.isCurrent())
        assertEquals(listOf(activation.requestId), fixture.acquisition.stops)
        fixture.acquisition.result(activation.requestId, true)
        assertNull(fixture.coordinator.controller.currentSessionToken())
        assertNull(fixture.coordinator.activeActivation)
    }

    @Test
    fun latestNaturalTerminalIsDeliveredExactlyOnceWithQueuedExecutor() {
        val callbacks = QueuedCoordinatorExecutor()
        val fixture = fixture(CoordinatorFixture(callbackExecutor = callbacks))
        val terminals = mutableListOf<VoiceActivation>()
        val host = fixture.host("host", onTerminal = { terminals += it })
        val activation = host.activate()!!
        callbacks.runAll()
        driveToSpeaking(fixture, callbacks)

        fixture.output.finishSpeech(SpeechResult.DONE)
        assertTrue(terminals.isEmpty())
        callbacks.runAll()

        assertEquals(listOf(activation), terminals)
        callbacks.runAll()
        assertEquals(1, terminals.size)
    }

    @Test
    fun queuedNaturalTerminalIsFencedByCrossHostReplacementEpoch() {
        val callbacks = QueuedCoordinatorExecutor()
        val fixture = fixture(CoordinatorFixture(callbackExecutor = callbacks))
        val terminals = mutableListOf<VoiceActivation>()
        val firstHost = fixture.host("first", onTerminal = { terminals += it })
        val secondHost = fixture.host("second")
        firstHost.activate()!!
        callbacks.runAll()
        driveToSpeaking(fixture, callbacks)
        fixture.output.finishSpeech(SpeechResult.DONE)

        secondHost.activate()!!
        assertEquals(VoiceState.LISTENING, fixture.coordinator.voiceSnapshot().state)
        callbacks.runNext()

        assertTrue(terminals.isEmpty())
        assertEquals(VoiceState.LISTENING, fixture.coordinator.voiceSnapshot().state)
        callbacks.runAll()
    }

    @Test
    fun queuedNaturalTerminalIsFencedBySameHostReplacementEpoch() {
        val callbacks = QueuedCoordinatorExecutor()
        val fixture = fixture(CoordinatorFixture(callbackExecutor = callbacks))
        val terminals = mutableListOf<VoiceActivation>()
        val host = fixture.host("host", onTerminal = { terminals += it })
        host.activate()!!
        callbacks.runAll()
        driveToSpeaking(fixture, callbacks)
        fixture.output.finishSpeech(SpeechResult.DONE)

        val replacement = host.activate()!!
        callbacks.runNext()

        assertTrue(terminals.isEmpty())
        assertEquals(replacement, fixture.coordinator.activeActivation)
        assertEquals(VoiceState.LISTENING, fixture.coordinator.voiceSnapshot().state)
        callbacks.runAll()
    }

    @Test
    fun newestNaturalTerminalAfterSuppressedOldIsDeliveredExactlyOnce() {
        val callbacks = QueuedCoordinatorExecutor()
        val fixture = fixture(CoordinatorFixture(callbackExecutor = callbacks))
        val terminals = mutableListOf<VoiceActivation>()
        val firstHost = fixture.host("first", onTerminal = { terminals += it })
        val secondHost = fixture.host("second", onTerminal = { terminals += it })
        firstHost.activate()!!
        callbacks.runAll()
        driveToSpeaking(fixture, callbacks)
        fixture.output.finishSpeech(SpeechResult.DONE)

        val second = secondHost.activate()!!
        callbacks.runAll()
        driveToSpeaking(fixture, callbacks)
        fixture.output.finishSpeech(SpeechResult.DONE)
        callbacks.runAll()

        assertEquals(listOf(second), terminals)
        callbacks.runAll()
        assertEquals(1, terminals.size)
    }

    @Test
    fun activationAlreadyInactiveAtFinishSuppressesTerminalButPublishesSnapshot() {
        val callbacks = QueuedCoordinatorExecutor()
        val fixture = fixture(CoordinatorFixture(callbackExecutor = callbacks))
        val terminals = mutableListOf<VoiceActivation>()
        val snapshots = mutableListOf<VoiceSnapshot>()
        val firstHost = fixture.host(
            "first",
            onSnapshot = { snapshots += it },
            onTerminal = { terminals += it },
        )
        val secondHost = fixture.host("second")
        val first = firstHost.activate()!!
        callbacks.runAll()

        secondHost.activate()!!
        callbacks.runAll()

        assertTrue(terminals.isEmpty())
        assertEquals(VoiceState.LISTENING, fixture.coordinator.voiceSnapshot().state)
        assertTrue(snapshots.any {
            it.activationRequestId == first.requestId && it.state == VoiceState.LISTENING
        })
    }

    @Test
    fun tokenlessFinishPublishesCurrentStandbyWithFinishingRequestIdentity() {
        val callbacks = QueuedCoordinatorExecutor()
        val fixture = fixture(CoordinatorFixture(callbackExecutor = callbacks))
        val snapshots = mutableListOf<VoiceSnapshot>()
        val host = fixture.host("host", onSnapshot = { snapshots += it })
        val activation = host.activate(VoiceActivationSource.HEADSET)!!

        fixture.acquisition.result(activation.requestId, false)
        callbacks.runAll()

        assertEquals(VoiceState.STANDBY, snapshots.last().state)
        assertEquals(activation.requestId, snapshots.last().activationRequestId)
        assertEquals(fixture.coordinator.voiceSnapshot(), snapshots.last())
        assertNull(fixture.coordinator.activeActivation)
    }

    @Test
    fun queuedResultFromOldActivationCannotOverwriteReplacement() {
        listOf(true, false).forEach { started ->
            val callbacks = QueuedCoordinatorExecutor()
            val fixture = fixture(CoordinatorFixture(callbackExecutor = callbacks))
            val oldResults = mutableListOf<Boolean>()
            val replacementResults = mutableListOf<Boolean>()
            val oldHost = fixture.host("old-$started")
            val replacementHost = fixture.host("replacement-$started")
            val old = oldHost.activate(VoiceActivationSource.HEADSET) { _, result ->
                oldResults += result
            }!!
            fixture.acquisition.result(old.requestId, started)

            val replacement = replacementHost.activate { _, result ->
                replacementResults += result
            }!!
            callbacks.runAll()

            assertTrue("stale result delivered for $started", oldResults.isEmpty())
            assertEquals(listOf(true), replacementResults)
            assertEquals(replacement.sessionToken, fixture.coordinator.controller.currentSessionToken())
        }
    }

    @Test
    fun permanentControllerStopFailureRemainsPendingWhileOtherStepsRetry() {
        val input = FakeCoordinatorSpeechInput().apply {
            stopFailure = IllegalStateException("controller cleanup failed")
        }
        val acquisition = FakeCoordinatorAcquisition().apply {
            stopFailuresBeforeSuccess = 1
        }
        val audioRouter = FakeCoordinatorAudioRouter().apply {
            releaseFailuresBeforeSuccess = 1
        }
        val fixture = fixture(
            CoordinatorFixture(
                input = input,
                acquisition = acquisition,
                audioRouter = audioRouter,
            ),
        )
        val host = fixture.host("host")
        val activation = host.activate(VoiceActivationSource.HEADSET)!!
        fixture.acquisition.result(activation.requestId, true)

        host.detach()

        assertEquals(2, acquisition.stops.count { it == activation.requestId })
        assertEquals(2, audioRouter.released.size)
        assertNotNull(activation.pendingCleanup)
        assertNotNull(input.activeCommand)
        assertNull(fixture.coordinator.activeActivation)

        input.stopFailure = null
        fixture.coordinator.close()

        assertNull(activation.pendingCleanup)
        assertNull(input.activeCommand)
    }

    @Test
    fun transientControllerStopFailureIsRetriedBeforeCleanupIsForgotten() {
        val input = FakeCoordinatorSpeechInput().apply {
            stopFailuresBeforeSuccess = 1
        }
        val fixture = fixture(CoordinatorFixture(input = input))
        val host = fixture.host("host")
        val activation = host.activate(VoiceActivationSource.HEADSET)!!
        fixture.acquisition.result(activation.requestId, true)
        val owner = input.activeCommand!!.owner

        host.detach()

        assertEquals(2, input.stoppedOwners.count { it === owner })
        assertNull(input.activeCommand)
        assertNull(activation.pendingCleanup)
        assertNull(fixture.coordinator.activeActivation)
    }

    @Test
    fun closeRetriesCleanupWhichRemainedFailedAfterBoundedRetry() {
        val acquisition = FakeCoordinatorAcquisition().apply {
            stopFailuresBeforeSuccess = Int.MAX_VALUE
        }
        val fixture = fixture(CoordinatorFixture(acquisition = acquisition))
        val host = fixture.host("host")
        val activation = host.activate(VoiceActivationSource.HEADSET)!!
        fixture.acquisition.result(activation.requestId, true)
        host.detach()
        assertNotNull(activation.pendingCleanup)
        val stopsAfterDetach = acquisition.stops.size

        acquisition.stopFailuresBeforeSuccess = 0
        fixture.coordinator.close()

        assertEquals(stopsAfterDetach + 1, acquisition.stops.size)
        assertNull(activation.pendingCleanup)
    }

    @Test
    fun terminalCausePropagatesAndNewTurnClearsIt() {
        val fixture = fixture()
        val host = fixture.host("host")
        val activation = host.activate()!!
        fixture.input.commandTranscript("stato")

        fixture.output.finishSpeech(SpeechResult.ERROR)

        assertEquals(VoiceTerminalCause.ERROR, activation.terminalCause)
        assertTrue(activation.naturalTerminal)
        assertEquals(VoiceTerminalCause.ERROR, fixture.coordinator.voiceSnapshot().terminalCause)
        host.activate()!!
        assertNull(fixture.coordinator.voiceSnapshot().terminalCause)
    }

    private fun driveToSpeaking(
        fixture: CoordinatorFixture,
        callbacks: QueuedCoordinatorExecutor,
    ) {
        fixture.input.commandTranscript("stato")
        callbacks.runAll()
        assertNotNull(fixture.output.active)
        assertEquals(VoiceState.SPEAKING, fixture.coordinator.voiceSnapshot().state)
    }

    private fun preparationFailureFixture(
        input: FakeCoordinatorSpeechInput,
    ): CoordinatorFixture {
        val store = InMemoryPendingNotificationStore()
        return fixture(
            CoordinatorFixture(
                input = input,
                notificationStore = store,
                notificationProcessorFactoryOverride = { speechOutput ->
                    val delegate = LocalNotificationCommandProcessor(store, speechOutput)
                    object : NotificationCommandProcessor by delegate {
                        override fun prepareActiveNotifications(): NotificationPreparation {
                            throw IllegalStateException("notification preparation failed")
                        }
                    }
                },
            ),
        )
    }

    private fun processorFixture(
        store: InMemoryPendingNotificationStore,
        onProviderCall: () -> Unit,
        onCancelPending: (NotificationCommandProcessor, () -> Boolean) -> Unit,
        output: FakeCoordinatorSpeechOutput = FakeCoordinatorSpeechOutput(),
    ): CoordinatorFixture = fixture(
        CoordinatorFixture(
            output = output,
            notificationStore = store,
            onProviderCall = onProviderCall,
            notificationProcessorFactoryOverride = { speechOutput ->
                val delegate = LocalNotificationCommandProcessor(store, speechOutput)
                object : NotificationCommandProcessor by delegate {
                    override fun cancelPending(fence: () -> Boolean) {
                        onCancelPending(delegate, fence)
                    }
                }
            },
        ),
    )

    private fun startupFailureFixture(
        input: FakeCoordinatorSpeechInput = FakeCoordinatorSpeechInput(),
        onProviderCall: () -> Unit,
    ): CoordinatorFixture {
        val store = InMemoryPendingNotificationStore()
        return fixture(
            CoordinatorFixture(
                input = input,
                notificationStore = store,
                onProviderCall = onProviderCall,
                notificationProcessorFactoryOverride = { speechOutput ->
                    val delegate = LocalNotificationCommandProcessor(store, speechOutput)
                    object : NotificationCommandProcessor by delegate {
                        override fun cancelPending(fence: () -> Boolean) {
                            throw IllegalStateException("startup action failed")
                        }
                    }
                },
            ),
        )
    }

    private fun fixture(): CoordinatorFixture = fixture(CoordinatorFixture())

    private fun fixture(fixture: CoordinatorFixture): CoordinatorFixture =
        fixture.also(fixtures::add)
}

internal class CoordinatorFixture(
    private val ioExecutor: Executor = Executor { it.run() },
    private val callbackExecutor: Executor = Executor { it.run() },
    synchronousCompletion: Boolean = false,
    synchronousResult: SpeechResult = SpeechResult.DONE,
    schedulerOverride: VoiceSessionScheduler? = null,
    input: FakeCoordinatorSpeechInput = FakeCoordinatorSpeechInput(synchronousCompletion),
    output: FakeCoordinatorSpeechOutput = FakeCoordinatorSpeechOutput(
        synchronousCompletion,
        synchronousResult,
    ),
    acquisition: FakeCoordinatorAcquisition = FakeCoordinatorAcquisition(),
    audioRouter: FakeCoordinatorAudioRouter = FakeCoordinatorAudioRouter(),
    notificationStore: InMemoryPendingNotificationStore = InMemoryPendingNotificationStore(),
    onProviderCall: () -> Unit = {},
    notificationProcessorFactoryOverride: ((SpeechOutput) -> NotificationCommandProcessor)? = null,
) {
    val input = input
    val output = output
    val acquisition = acquisition
    val scheduler = ManualTimeoutScheduler()
    val audioRouter = audioRouter
    val store = notificationStore
    private val provider = object : AssistantGatewayProvider {
        override fun get(): AssistantGateway = AssistantGateway { _, _ ->
            onProviderCall()
            AssistantDirective.Speak("risposta")
        }

        override fun search(request: SearchRequest): String {
            onProviderCall()
            return "risposta ${request.query}"
        }
    }

    val coordinator = VoiceSessionCoordinator(
        speechInput = input,
        gatewayProvider = provider,
        directiveHandlerFactory = { speechOutput ->
            DirectiveHandler { directive ->
                if (directive is AssistantDirective.Speak) {
                    speechOutput.speak(directive.text)
                }
            }
        },
        notificationProcessorFactory = notificationProcessorFactoryOverride ?: { speechOutput ->
            LocalNotificationCommandProcessor(store = store, output = speechOutput)
        },
        speechOutput = output,
        store = store,
        ioExecutor = ioExecutor,
        notificationExecutor = Executor { it.run() },
        callbackExecutor = callbackExecutor,
        searchExecutor = ioExecutor,
        acquisition = acquisition,
        audioRouter = audioRouter,
        scheduler = schedulerOverride ?: scheduler,
    )

    fun host(
        name: String,
        onSnapshot: (VoiceSnapshot) -> Unit = {},
        onTerminal: (VoiceActivation) -> Unit = {},
    ): VoiceHostRegistration = coordinator.register(
        hostId = name,
        listener = VoiceStateListener(onSnapshot),
        onTerminal = onTerminal,
    )

    fun close() {
        coordinator.close()
    }
}

internal fun driveFixtureToSpeaking(
    fixture: CoordinatorFixture,
    callbacks: QueuedCoordinatorExecutor,
) {
    fixture.input.commandTranscript("stato")
    callbacks.runAll()
    check(fixture.output.active != null)
    check(fixture.coordinator.voiceSnapshot().state == VoiceState.SPEAKING)
}

internal class QueuedCoordinatorExecutor : Executor {
    val tasks = mutableListOf<Runnable>()

    override fun execute(command: Runnable) {
        tasks += command
    }

    fun runNext() {
        check(tasks.isNotEmpty()) { "No queued callback" }
        tasks.removeAt(0).run()
    }

    fun runAll() {
        while (tasks.isNotEmpty()) {
            runNext()
        }
    }
}

internal class FakeCoordinatorAcquisition : VoiceSessionAcquisition {
    val starts = mutableListOf<Long>()
    val stops = mutableListOf<Long>()
    private val callbacks = mutableMapOf<Long, (Boolean) -> Unit>()
    var onStart: (Long) -> Unit = {}
    var stopFailuresBeforeSuccess = 0

    override fun start(requestId: Long, onResult: (Boolean) -> Unit) {
        starts += requestId
        callbacks[requestId] = onResult
        onStart(requestId)
    }

    override fun stop(requestId: Long) {
        stops += requestId
        if (stopFailuresBeforeSuccess > 0) {
            stopFailuresBeforeSuccess -= 1
            throw IllegalStateException("acquisition stop failed")
        }
        // Deliberately retain the callback so tests can simulate a late platform result.
    }

    fun result(requestId: Long, started: Boolean) {
        callbacks[requestId]?.invoke(started)
    }
}

internal class FakeCoordinatorAudioRouter : VoiceSessionAudioRouter {
    val acquired = mutableListOf<String>()
    val released = mutableListOf<String>()
    var releaseFailuresBeforeSuccess = 0

    override fun acquire(owner: String) {
        acquired += owner
    }

    override fun release(owner: String) {
        released += owner
        if (releaseFailuresBeforeSuccess > 0) {
            releaseFailuresBeforeSuccess -= 1
            throw IllegalStateException("audio release failed")
        }
    }
}

internal class FakeCoordinatorSpeechInput(
    private val synchronousCompletion: Boolean = false,
) : SpeechInput {
    data class Call(
        val owner: Any,
        val fence: () -> Boolean,
        val onTranscript: (String) -> Unit,
        val onPartial: (String) -> Unit,
        val onError: () -> Unit,
    )

    var activeCommand: Call? = null
        private set
    var activeBargeIn: Call? = null
        private set
    val stoppedOwners = mutableListOf<Any>()
    val commandStartOwners = mutableListOf<Any>()
    var stopFailure: RuntimeException? = null
    var stopFailuresBeforeSuccess = 0

    override fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit) {
        error("Coordinator tests must use owned input")
    }

    override fun startOwned(
        owner: Any,
        fence: () -> Boolean,
        onTranscript: (String) -> Unit,
        onError: () -> Unit,
    ) {
        if (fence()) {
            commandStartOwners += owner
            activeCommand = Call(owner, fence, onTranscript, {}, onError)
            if (synchronousCompletion) {
                commandTranscript("stato")
            }
        }
    }

    override fun startOwned(
        owner: Any,
        fence: () -> Boolean,
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onError: () -> Unit,
    ) {
        if (fence()) {
            activeBargeIn = Call(owner, fence, onTranscript, onPartialTranscript, onError)
        }
    }

    override fun stopOwned(owner: Any) {
        stoppedOwners += owner
        stopFailure?.let { throw it }
        if (stopFailuresBeforeSuccess > 0) {
            stopFailuresBeforeSuccess -= 1
            throw IllegalStateException("transient stop failure")
        }
        if (activeCommand?.owner === owner) activeCommand = null
        if (activeBargeIn?.owner === owner) activeBargeIn = null
    }

    override fun stop() {
        error("Coordinator tests must use owner-scoped stop")
    }

    override fun close() = Unit

    fun commandTranscript(value: String) {
        val call = activeCommand
        activeCommand = null
        call?.onTranscript?.invoke(value)
    }

    fun bargeInTranscript(value: String) {
        val call = activeBargeIn
        activeBargeIn = null
        call?.onTranscript?.invoke(value)
    }
}

internal class FakeCoordinatorSpeechOutput(
    private val synchronousCompletion: Boolean = false,
    private val synchronousResult: SpeechResult = SpeechResult.DONE,
) : SpeechOutput {
    data class Request(
        val text: String,
        val owner: Any?,
        val onComplete: (SpeechResult) -> Unit,
    )

    val requests = mutableListOf<Request>()
    val stoppedOwners = mutableListOf<Any>()
    var active: Request? = null
        private set
    var speakFailure: RuntimeException? = null
    var stopFailure: RuntimeException? = null
    var stopFailuresBeforeSuccess = 0

    override fun speak(text: String) {
        dispatch(text, null, {}, {})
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
        speakFailure?.let { throw it }
        val request = Request(text, owner, onComplete)
        requests += request
        active = request
        onStart()
        if (synchronousCompletion) {
            active = null
            onComplete(synchronousResult)
        }
    }

    override fun stopOwned(owner: Any) {
        stoppedOwners += owner
        stopFailure?.let { throw it }
        if (stopFailuresBeforeSuccess > 0) {
            stopFailuresBeforeSuccess -= 1
            throw IllegalStateException("transient output stop failure")
        }
        if (active?.owner === owner) {
            active = null
        }
    }

    override fun stop() {
        error("Coordinator tests must use owner-scoped stop")
    }

    fun finishSpeech(result: SpeechResult) {
        val current = active ?: requests.lastOrNull() ?: return
        active = null
        current.onComplete(result)
    }
}
