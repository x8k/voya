package it.x8k.voya.platform

import android.Manifest
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
class AndroidSpeechInputTest {
    private val context = RuntimeEnvironment.getApplication() as Application
    private val looper = shadowOf(Looper.getMainLooper())
    private val factory = FakeRecognizerFactory()
    private val events = mutableListOf<String>()

    @Before
    fun grantMicrophonePermission() {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
    }

    @Test
    fun stopSuppressesOldCallbacksBeforeAndAfterLooperDrain() {
        val input = input()
        start(input, "G1")
        looper.runOneTask()
        val oldRecognizer = factory.controllers.single()
        val oldListener = oldRecognizer.listeners.single()

        oldListener.onPartialResults(results("queued old"))
        input.stop()
        oldListener.onResults(results("old final"))
        oldListener.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        looper.idle()

        assertEquals(1, oldRecognizer.stopCalls)
        assertTrue(events.isEmpty())

        oldListener.onPartialResults(results("late old"))
        oldListener.onResults(results("late final"))
        oldListener.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        looper.idle()

        assertTrue(events.isEmpty())
    }

    @Test
    fun newStartDestroysOldSessionAndDeliversNewResultsExactlyOnce() {
        val input = input()
        start(input, "G1")
        looper.runOneTask()
        val oldRecognizer = factory.controllers.single()
        val oldListener = oldRecognizer.listeners.single()

        input.stop()
        start(input, "G2")
        looper.idle()

        assertEquals(2, factory.createCalls)
        val newRecognizer = factory.controllers[1]
        assertEquals(0, oldRecognizer.stopCalls)
        assertEquals(1, oldRecognizer.destroyCalls)
        assertEquals(1, newRecognizer.startCalls)
        assertEquals(
            listOf("R0:create", "R0:start", "R0:destroy", "R1:create", "R1:start"),
            factory.hardwareEvents,
        )

        oldListener.onPartialResults(results("old partial"))
        oldListener.onResults(results("old final"))
        oldListener.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        looper.idle()
        assertTrue(events.isEmpty())

        val newListener = newRecognizer.listeners.single()
        newListener.onPartialResults(results("new partial"))
        newListener.onResults(results("new final"))
        newListener.onResults(results("duplicate final"))
        newListener.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        looper.idle()

        assertEquals(
            listOf("G2:partial:new partial", "G2:final:new final"),
            events,
        )
        assertEquals(1, events.count { it == "G2:final:new final" })
    }

    @Test
    fun queuedStartFollowedByStopNeverReachesRecognizer() {
        val input = input()

        start(input, "G1")
        input.stop()
        looper.idle()

        assertEquals(0, factory.createCalls)
        assertTrue(factory.hardwareEvents.isEmpty())
        assertTrue(events.isEmpty())
    }

    @Test
    fun queuedStartFollowedByCloseNeverReachesRecognizer() {
        val input = input()

        start(input, "G1")
        input.close()
        start(input, "G2")
        looper.idle()

        assertEquals(0, factory.createCalls)
        assertTrue(factory.hardwareEvents.isEmpty())
        assertTrue(events.isEmpty())
    }

    @Test
    fun backToBackStartsOnlyStartNewestGeneration() {
        val input = input()

        start(input, "G1")
        start(input, "G2")
        looper.idle()

        assertEquals(1, factory.createCalls)
        val current = factory.controllers.single()
        assertEquals(1, current.startCalls)
        assertEquals(listOf("R0:create", "R0:start"), factory.hardwareEvents)

        current.listeners.single().onResults(results("new final"))
        looper.idle()

        assertEquals(listOf("G2:final:new final"), events)
    }

    @Test
    fun closeDestroysRecognizerAndSuppressesLateResults() {
        val input = input()
        start(input, "G1")
        looper.runOneTask()
        val oldRecognizer = factory.controllers.single()
        val oldListener = oldRecognizer.listeners.single()

        input.close()
        input.close()
        input.stop()
        start(input, "G2")
        oldListener.onResults(results("late final"))
        looper.idle()

        assertEquals(1, oldRecognizer.startCalls)
        assertEquals(0, oldRecognizer.stopCalls)
        assertEquals(1, oldRecognizer.destroyCalls)
        assertEquals(1, factory.createCalls)
        assertTrue(events.isEmpty())
    }

    @Test
    fun closeDuringRecognizerSetupPreventsHardwareStart() {
        lateinit var input: AndroidSpeechInput
        factory.onCreate = { input.close() }
        input = input()

        start(input, "G1")
        looper.idle()

        val current = factory.controllers.single()
        assertEquals(0, current.startCalls)
        assertEquals(1, current.destroyCalls)
        assertTrue(events.isEmpty())
    }

    @Test
    fun stopDuringRecognizerSetupDestroysNeverStartedRecognizer() {
        lateinit var input: AndroidSpeechInput
        factory.onCreate = { input.stop() }
        input = input()

        start(input, "G1")
        looper.idle()

        val current = factory.controllers.single()
        assertEquals(0, current.startCalls)
        assertEquals(0, current.stopCalls)
        assertEquals(1, current.destroyCalls)
        assertTrue(events.isEmpty())
    }

    @Test
    fun unavailableReplacementDestroysPreviousRecognizer() {
        var available = true
        val input = input(recognitionAvailable = { available })
        start(input, "G1")
        looper.runOneTask()
        val oldRecognizer = factory.controllers.single()
        available = false

        start(input, "G2")
        looper.idle()

        assertEquals(listOf("G2:error"), events)
        assertEquals(1, factory.createCalls)
        assertEquals(1, oldRecognizer.destroyCalls)
        assertEquals(
            listOf("R0:create", "R0:start", "R0:destroy"),
            factory.hardwareEvents,
        )
    }

    @Test
    fun failedDestroyRemainsRetryable() {
        val input = input()
        start(input, "G1")
        looper.runOneTask()
        val oldRecognizer = factory.controllers.single()
        oldRecognizer.destroyFailure = IllegalStateException("destroy failed")

        start(input, "G2")
        looper.idle()

        assertEquals(listOf("G2:error"), events)
        assertEquals(1, factory.createCalls)
        assertEquals(1, oldRecognizer.destroyCalls)

        oldRecognizer.destroyFailure = null
        input.close()
        looper.idle()

        assertEquals(2, oldRecognizer.destroyCalls)
        assertEquals(1, factory.createCalls)
    }

    @Test
    fun closeDestroyFailureIsContainedAndRetried() {
        val input = input()
        start(input, "G1")
        looper.runOneTask()
        val oldRecognizer = factory.controllers.single()
        oldRecognizer.destroyFailure = IllegalStateException("destroy failed")

        input.close()
        looper.idle()

        assertEquals(1, oldRecognizer.destroyCalls)
        assertTrue(events.isEmpty())

        oldRecognizer.destroyFailure = null
        input.close()
        looper.idle()

        assertEquals(2, oldRecognizer.destroyCalls)
    }

    @Test
    fun permissionErrorsAreGenerationScoped() {
        shadowOf(context).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val input = input()
        start(input, "G1")
        looper.runOneTask()

        input.stop()
        looper.idle()
        assertTrue(events.isEmpty())

        start(input, "G2")
        looper.idle()

        assertEquals(listOf("G2:error"), events)
        assertEquals(0, factory.createCalls)
    }

    @Test
    fun unavailableRecognitionErrorsAreGenerationScoped() {
        val input = input(recognitionAvailable = { false })
        start(input, "G1")
        looper.runOneTask()

        input.stop()
        looper.idle()
        assertTrue(events.isEmpty())

        start(input, "G2")
        looper.idle()

        assertEquals(listOf("G2:error"), events)
        assertEquals(0, factory.createCalls)
    }

    @Test
    fun startExceptionsDestroyRecognizerAndFenceLateCallbacks() {
        factory.startFailure = IllegalStateException("broken recognizer")
        val input = input()
        start(input, "G1")
        looper.runOneTask()
        val first = factory.controllers.single()
        assertEquals(1, first.destroyCalls)

        first.listeners.single().onResults(results("late final"))
        input.stop()
        looper.idle()
        assertTrue(events.isEmpty())
        assertEquals(0, first.stopCalls)

        start(input, "G2")
        looper.idle()

        assertEquals(listOf("G2:error"), events)
        assertEquals(2, factory.createCalls)
        val second = factory.controllers[1]
        assertEquals(1, second.startCalls)
        assertEquals(1, second.destroyCalls)

        second.listeners.single().onResults(results("late final"))
        second.listeners.single().onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        looper.idle()

        assertEquals(listOf("G2:error"), events)
    }

    @Test
    fun currentRecognizerErrorIsTerminal() {
        val input = input()
        start(input, "G1")
        looper.runOneTask()
        val listener = factory.controllers.single().listeners.single()

        listener.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        listener.onResults(results("late final"))
        listener.onPartialResults(results("late partial"))
        looper.idle()

        assertEquals(listOf("G1:error"), events)
    }

    @Test
    fun blankFinalResultIsTerminalError() {
        val input = input()
        start(input, "G1")
        looper.runOneTask()
        val listener = factory.controllers.single().listeners.single()

        listener.onResults(results("   "))
        listener.onResults(results("late final"))
        looper.idle()

        assertEquals(listOf("G1:error"), events)
    }

    @Test
    fun publicCallsDoNotWaitForPostedHardwareWork() {
        val input = input()
        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.submit {
                start(input, "background")
                input.stop()
                input.close()
            }.get(5, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }

        looper.idle()

        assertEquals(0, factory.createCalls)
        assertTrue(factory.hardwareEvents.isEmpty())
        assertTrue(events.isEmpty())
    }

    @Test
    fun entryFenceLatchRaceCannotOvertakeReplacement() {
        val input = input()
        val ownerA = Any()
        val ownerB = Any()
        val fenceA = AtomicBoolean(true)
        val fenceChecks = AtomicInteger(0)
        val outerFenceEntered = CountDownLatch(1)
        val releaseOuterFence = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val pendingA = executor.submit {
                startOwned(
                    input,
                    ownerA,
                    {
                        // Capture the outer result before pausing. Only this test instrumentation
                        // blocks; the second call is the contracted atomic recheck under stateLock.
                        val result = fenceA.get()
                        if (fenceChecks.incrementAndGet() == 1) {
                            outerFenceEntered.countDown()
                            check(releaseOuterFence.await(5, TimeUnit.SECONDS))
                        }
                        result
                    },
                    "A",
                )
            }
            assertTrue(outerFenceEntered.await(5, TimeUnit.SECONDS))

            // B publishes while A is between its outer fence check and stateLock.
            fenceA.set(false)
            startOwned(input, ownerB, { true }, "B")
            releaseOuterFence.countDown()
            pendingA.get(5, TimeUnit.SECONDS)

            looper.idle()

            assertEquals(1, factory.createCalls)
            val current = factory.controllers.single()
            assertEquals(1, current.startCalls)
            current.listeners.single().onResults(results("from B"))
            looper.idle()
            assertEquals(listOf("B:final:from B"), events)
            assertEquals(2, fenceChecks.get())
        } finally {
            releaseOuterFence.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun ownedStartWithFalseEntryFenceLeavesCurrentOwnerUntouched() {
        val input = input()
        val currentOwner = EqualOwner("same")
        val equalButDistinctOwner = EqualOwner("same")
        startOwned(input, currentOwner, { true }, "B")
        looper.runOneTask()
        val current = factory.controllers.single()

        startOwned(input, equalButDistinctOwner, { false }, "A")
        input.stopOwned(equalButDistinctOwner)
        looper.idle()

        assertEquals(1, factory.createCalls)
        assertEquals(0, current.stopCalls)
        assertEquals(0, current.destroyCalls)
        current.listeners.single().onResults(results("still current"))
        looper.idle()
        assertEquals(listOf("B:final:still current"), events)
    }

    @Test
    fun staleOwnedStartDoesNotInvalidateReplacement() {
        val input = input()
        val ownerA = Any()
        val ownerB = Any()
        var fenceA = true
        startOwned(input, ownerA, { fenceA }, "A")
        startOwned(input, ownerB, { true }, "B")
        fenceA = false

        looper.idle()

        assertEquals(1, factory.createCalls)
        val current = factory.controllers.single()
        current.listeners.single().onResults(results("from B"))
        looper.idle()
        assertEquals(listOf("B:final:from B"), events)
    }

    @Test
    fun ownedStartRechecksFenceAtMainDispatch() {
        val input = input()
        var fence = true
        startOwned(input, Any(), { fence }, "A")
        fence = false

        looper.idle()

        assertEquals(0, factory.createCalls)
        assertTrue(factory.hardwareEvents.isEmpty())
        assertTrue(events.isEmpty())
    }

    @Test
    fun ownedStopWithMismatchedOwnerCannotInvalidateOrStopB() {
        val input = input()
        val ownerA = Any()
        val ownerB = Any()
        startOwned(input, ownerB, { true }, "B")
        looper.runOneTask()
        val current = factory.controllers.single()
        val listener = current.listeners.single()

        input.stopOwned(ownerA)
        listener.onPartialResults(results("partial B"))
        listener.onResults(results("final B"))
        looper.idle()

        assertEquals(0, current.stopCalls)
        // The mismatched stop did nothing; normal terminal delivery destroyed B's recognizer.
        assertEquals(1, current.destroyCalls)
        assertEquals(
            listOf("B:partial:partial B", "B:final:final B"),
            events,
        )
    }

    @Test
    fun matchingOwnedStopInvalidatesAndStopsOnlyItsRequest() {
        val input = input()
        val owner = Any()
        startOwned(input, owner, { true }, "A")
        looper.runOneTask()
        val current = factory.controllers.single()
        val listener = current.listeners.single()

        input.stopOwned(owner)
        looper.idle()
        listener.onResults(results("late A"))
        looper.idle()

        assertEquals(1, current.stopCalls)
        assertTrue(events.isEmpty())
    }

    @Test
    fun queuedOwnedStopRechecksOwnerAndGenerationBeforeStopping() {
        val input = input()
        val ownerA = Any()
        val ownerB = Any()
        startOwned(input, ownerA, { true }, "A")
        input.stopOwned(ownerA)
        startOwned(input, ownerB, { true }, "B")

        looper.idle()

        assertEquals(1, factory.createCalls)
        val current = factory.controllers.single()
        assertEquals(0, current.stopCalls)
        current.listeners.single().onResults(results("new B"))
        looper.idle()
        assertEquals(listOf("B:final:new B"), events)
    }

    @Test
    fun ownedCallbacksRecheckFenceAtMainDelivery() {
        val input = input()
        val owner = Any()
        var fence = true
        startOwned(input, owner, { fence }, "A")
        looper.runOneTask()
        val current = factory.controllers.single()
        val listener = current.listeners.single()
        listener.onPartialResults(results("partial"))
        listener.onResults(results("final"))
        fence = false

        looper.idle()

        assertTrue(events.isEmpty())
        assertEquals(0, current.stopCalls)
        input.stopOwned(owner)
        looper.idle()
        assertEquals(1, current.stopCalls)
        input.close()
        looper.idle()
        assertEquals(1, current.destroyCalls)
    }

    @Test
    fun ownedCallbackRejectedAfterTerminalClaimDestroysExactRecognizer() {
        val input = input()
        val owner = Any()
        var rejectDelivery = false
        var deliveryFenceChecks = 0
        val fence = {
            if (rejectDelivery) {
                deliveryFenceChecks += 1
                deliveryFenceChecks != 2
            } else {
                true
            }
        }
        startOwned(input, owner, fence, "A")
        looper.runOneTask()
        val current = factory.controllers.single()
        rejectDelivery = true

        current.listeners.single().onResults(results("rejected"))
        looper.idle()

        assertEquals(2, deliveryFenceChecks)
        assertTrue(events.isEmpty())
        assertEquals(0, current.stopCalls)
        assertEquals(1, current.destroyCalls)
        input.stopOwned(owner)
        input.close()
        looper.idle()
        assertEquals(0, current.stopCalls)
        assertEquals(1, current.destroyCalls)
    }

    @Test
    fun beginningAndEndAreDeliveredAsNonterminalCommandsBeforeFinal() {
        val input = input()
        val owner = Any()
        input.startOwned(
            owner = owner,
            fence = { true },
            onTranscript = { events += "final:$it" },
            onPartialTranscript = { events += "partial:$it" },
            onError = { events += "error" },
            onBeginningOfSpeech = { events += "beginning" },
            onEndOfSpeech = { events += "end" },
        )
        looper.runOneTask()
        val listener = factory.controllers.single().listeners.single()

        listener.onBeginningOfSpeech()
        listener.onPartialResults(results("parziale"))
        listener.onEndOfSpeech()
        listener.onResults(results("finale"))
        looper.idle()

        assertEquals(
            listOf("beginning", "partial:parziale", "end", "final:finale"),
            events,
        )
    }

    @Test
    fun beginningAndEndAfterOwnedStopRemainFenced() {
        val input = input()
        val owner = Any()
        input.startOwned(
            owner = owner,
            fence = { true },
            onTranscript = { events += "final:$it" },
            onPartialTranscript = { events += "partial:$it" },
            onError = { events += "error" },
            onBeginningOfSpeech = { events += "beginning" },
            onEndOfSpeech = { events += "end" },
        )
        looper.runOneTask()
        val recognizer = factory.controllers.single()
        val listener = recognizer.listeners.single()
        input.stopOwned(owner)

        listener.onBeginningOfSpeech()
        listener.onEndOfSpeech()
        listener.onPartialResults(results("tardivo"))
        listener.onResults(results("tardivo"))
        looper.idle()

        assertTrue(events.isEmpty())
        assertEquals(1, recognizer.stopCalls)
    }

    @Test
    fun cancelOwnedStopsDestroysAndFencesLateCallbacks() {
        val input = input()
        val owner = Any()
        startOwned(input, owner, { true }, "G1")
        looper.runOneTask()
        val recognizer = factory.controllers.single()
        val listener = recognizer.listeners.single()

        input.cancelOwned(owner)
        looper.idle()
        listener.onResults(results("tardivo"))
        listener.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        looper.idle()

        assertEquals(1, recognizer.stopCalls)
        assertEquals(1, recognizer.destroyCalls)
        assertTrue(events.isEmpty())
    }

    @Test
    fun cancelOwnedDestroysAfterStopFailureAndRetriesDestroyOnce() {
        val input = input()
        val owner = Any()
        startOwned(input, owner, { true }, "G1")
        looper.runOneTask()
        val recognizer = factory.controllers.single()
        recognizer.stopFailure = IllegalStateException("stop failed")
        recognizer.destroyFailuresBeforeSuccess = 1

        input.cancelOwned(owner)
        looper.idle()

        assertEquals(1, recognizer.stopCalls)
        assertEquals(2, recognizer.destroyCalls)
        input.close()
        looper.idle()
        assertEquals(2, recognizer.destroyCalls)
    }

    @Test
    fun closeRetriesRecognizerWhoseDestroyStillFails() {
        val input = input()
        val owner = Any()
        startOwned(input, owner, { true }, "G1")
        looper.runOneTask()
        val recognizer = factory.controllers.single()
        recognizer.destroyFailure = IllegalStateException("destroy failed")

        input.cancelOwned(owner)
        looper.idle()
        assertEquals(2, recognizer.destroyCalls)

        input.close()
        looper.idle()
        assertEquals(3, recognizer.destroyCalls)
    }

    @Test
    fun terminalDestroyFailureDelaysTranscriptUntilSuccessfulRetry() {
        val input = input()
        start(input, "G1")
        looper.runOneTask()
        val recognizer = factory.controllers.single()
        recognizer.destroyFailuresBeforeSuccess = 1

        recognizer.listeners.single().onResults(results("final"))
        looper.runOneTask()

        assertTrue(events.isEmpty())
        assertEquals(1, recognizer.destroyCalls)

        looper.runOneTask()

        assertEquals(listOf("G1:final:final"), events)
        assertEquals(2, recognizer.destroyCalls)
    }

    @Test
    fun permanentTerminalDestroyFailureEmitsErrorWithoutTranscript() {
        val input = input()
        start(input, "G1")
        looper.runOneTask()
        val recognizer = factory.controllers.single()
        recognizer.destroyFailure = IllegalStateException("destroy failed")

        recognizer.listeners.single().onResults(results("private final"))
        looper.runOneTask()
        assertTrue(events.isEmpty())
        looper.runOneTask()

        assertEquals(listOf("G1:error"), events)
        assertEquals(2, recognizer.destroyCalls)

        input.close()
        looper.idle()
        assertEquals(3, recognizer.destroyCalls)
        assertEquals(listOf("G1:error"), events)
    }

    @Test
    fun replacementDestroyInvalidatesPendingTerminalRetryAndPreservesNewRecognizer() {
        val input = input()
        start(input, "G1")
        looper.runOneTask()
        val oldRecognizer = factory.controllers.single()
        oldRecognizer.destroyFailuresBeforeSuccess = 1

        oldRecognizer.listeners.single().onResults(results("old final"))
        looper.runOneTask()
        start(input, "G2")
        looper.idle()

        assertTrue(events.isEmpty())
        assertEquals(2, oldRecognizer.destroyCalls)
        assertEquals(2, factory.createCalls)

        val newRecognizer = factory.controllers[1]
        newRecognizer.listeners.single().onResults(results("new final"))
        looper.idle()

        assertEquals(listOf("G2:final:new final"), events)
        assertEquals(1, newRecognizer.destroyCalls)
    }

    private fun input(
        recognitionAvailable: () -> Boolean = { true },
    ) = AndroidSpeechInput(context, factory, recognitionAvailable)

    private fun start(input: AndroidSpeechInput, name: String) {
        input.startListening(
            onTranscript = { events += "$name:final:$it" },
            onPartialTranscript = { events += "$name:partial:$it" },
            onError = { events += "$name:error" },
        )
    }

    private fun startOwned(
        input: AndroidSpeechInput,
        owner: Any,
        fence: () -> Boolean,
        name: String,
    ) {
        input.startOwned(
            owner = owner,
            fence = fence,
            onTranscript = { events += "$name:final:$it" },
            onPartialTranscript = { events += "$name:partial:$it" },
            onError = { events += "$name:error" },
        )
    }

    private fun results(value: String) = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(value))
    }

    private data class EqualOwner(val value: String)

    private class FakeRecognizerFactory : AndroidSpeechInput.RecognizerFactory {
        val controllers = mutableListOf<FakeRecognizerController>()
        val hardwareEvents = mutableListOf<String>()
        var createCalls = 0
            private set
        var startFailure: RuntimeException? = null
        var onCreate: (() -> Unit)? = null

        override fun create(): AndroidSpeechInput.RecognizerController {
            createCalls += 1
            val name = "R${controllers.size}"
            val controller = FakeRecognizerController(name, hardwareEvents, startFailure)
            controllers += controller
            hardwareEvents += "$name:create"
            onCreate?.invoke()
            return controller
        }
    }

    private class FakeRecognizerController(
        private val name: String,
        private val hardwareEvents: MutableList<String>,
        private val startFailure: RuntimeException?,
    ) : AndroidSpeechInput.RecognizerController {
        val listeners = mutableListOf<RecognitionListener>()
        var startCalls = 0
            private set
        var stopCalls = 0
            private set
        var destroyCalls = 0
            private set
        var destroyFailure: RuntimeException? = null
        var destroyFailuresBeforeSuccess = 0
        var stopFailure: RuntimeException? = null

        override fun setRecognitionListener(listener: RecognitionListener) {
            listeners += listener
        }

        override fun startListening(intent: Intent) {
            startCalls += 1
            hardwareEvents += "$name:start"
            startFailure?.let { throw it }
        }

        override fun stopListening() {
            stopCalls += 1
            hardwareEvents += "$name:stop"
            stopFailure?.let { throw it }
        }

        override fun destroy() {
            destroyCalls += 1
            hardwareEvents += "$name:destroy"
            if (destroyFailuresBeforeSuccess > 0) {
                destroyFailuresBeforeSuccess -= 1
                throw IllegalStateException("destroy failed")
            }
            destroyFailure?.let { throw it }
        }
    }
}
