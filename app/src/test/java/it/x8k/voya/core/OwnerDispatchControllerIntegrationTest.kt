package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class OwnerDispatchControllerIntegrationTest {
    @Test
    fun staleInputStartEntryIsRejectedBeforeRawAllocation() {
        val fixture = Fixture()
        val oldStartEntered = CountDownLatch(1)
        val releaseOldStart = CountDownLatch(1)
        fixture.input.beforeFence = {
            oldStartEntered.countDown()
            check(releaseOldStart.await(5, TimeUnit.SECONDS))
        }
        val oldCaller = thread { fixture.controller.onCombadgePressed() }
        assertTrue(oldStartEntered.await(5, TimeUnit.SECONDS))

        fixture.controller.interrupt()
        fixture.controller.onCombadgePressed()
        val replacement = fixture.input.allocations.single()
        releaseOldStart.countDown()
        join(oldCaller)

        assertEquals(2, fixture.input.calls.size)
        assertEquals(1, fixture.input.allocations.size)
        assertSame(replacement.call, fixture.input.calls[1])
        assertEquals(0, fixture.input.legacyStarts)
        fixture.input.emitTranscript(replacement, "stato")
        assertEquals(1, fixture.gatewayCalls)
    }

    @Test
    fun staleInputStartDispatchFailsAllocationRecheck() {
        val fixture = Fixture()
        val oldStartEntered = CountDownLatch(1)
        val releaseOldStart = CountDownLatch(1)
        fixture.input.afterFence = {
            oldStartEntered.countDown()
            check(releaseOldStart.await(5, TimeUnit.SECONDS))
        }
        val oldCaller = thread { fixture.controller.onCombadgePressed() }
        assertTrue(oldStartEntered.await(5, TimeUnit.SECONDS))

        fixture.controller.interrupt()
        fixture.controller.onCombadgePressed()
        val replacement = fixture.input.allocations.single()
        releaseOldStart.countDown()
        join(oldCaller)

        assertEquals(2, fixture.input.calls.size)
        assertEquals(1, fixture.input.allocations.size)
        assertSame(replacement.call, fixture.input.calls[1])
        assertSame(replacement, fixture.input.activeAllocation)
        fixture.input.emitTranscript(replacement, "stato")
        assertEquals(1, fixture.gatewayCalls)
    }

    @Test
    fun staleOutputDispatchFailsAllocationRecheck() {
        val fixture = Fixture(response = "old")
        val oldDispatchEntered = CountDownLatch(1)
        val releaseOldDispatch = CountDownLatch(1)
        fixture.output.afterFence = {
            oldDispatchEntered.countDown()
            check(releaseOldDispatch.await(5, TimeUnit.SECONDS))
        }
        val oldCaller = thread { fixture.controller.onTranscript("stato") }
        assertTrue(oldDispatchEntered.await(5, TimeUnit.SECONDS))

        fixture.controller.interrupt()
        fixture.response = "new"
        fixture.controller.onTranscript("stato")
        val replacement = fixture.output.allocations.single()
        releaseOldDispatch.countDown()
        join(oldCaller)

        assertEquals(2, fixture.output.calls.size)
        assertEquals(listOf("new"), fixture.output.allocations.map { it.call.text })
        assertSame(replacement, fixture.output.activeAllocation)
        assertEquals(0, fixture.output.legacySpeakCalls)
    }

    @Test
    fun lateOldInputStopCannotStopReplacement() {
        val fixture = Fixture()
        fixture.controller.onCombadgePressed()
        val old = fixture.input.allocations.single()
        val oldStopEntered = CountDownLatch(1)
        val releaseOldStop = CountDownLatch(1)
        fixture.input.beforeStop = {
            oldStopEntered.countDown()
            check(releaseOldStop.await(5, TimeUnit.SECONDS))
        }
        val oldCaller = thread { fixture.controller.interrupt() }
        assertTrue(oldStopEntered.await(5, TimeUnit.SECONDS))

        fixture.controller.onCombadgePressed()
        val replacement = fixture.input.allocations.last()
        assertNotSame(old, replacement)
        assertSame(replacement, fixture.input.activeAllocation)
        releaseOldStop.countDown()
        join(oldCaller)

        assertSame(replacement, fixture.input.activeAllocation)
        assertTrue(fixture.input.stoppedOwners.none { it === replacement.call.owner })
        assertEquals(0, fixture.input.legacyStops)
        fixture.input.emitTranscript(replacement, "stato")
        assertEquals(1, fixture.gatewayCalls)
    }

    @Test
    fun lateOldOutputStopCannotStopReplacement() {
        val fixture = Fixture(response = "old")
        fixture.controller.onTranscript("stato")
        val old = fixture.output.allocations.single()
        val oldStopEntered = CountDownLatch(1)
        val releaseOldStop = CountDownLatch(1)
        fixture.output.beforeStop = {
            oldStopEntered.countDown()
            check(releaseOldStop.await(5, TimeUnit.SECONDS))
        }
        val oldCaller = thread { fixture.controller.interrupt() }
        assertTrue(oldStopEntered.await(5, TimeUnit.SECONDS))

        fixture.response = "new"
        fixture.controller.onTranscript("stato")
        val replacement = fixture.output.allocations.last()
        assertNotSame(old, replacement)
        assertSame(replacement, fixture.output.activeAllocation)
        releaseOldStop.countDown()
        join(oldCaller)

        assertSame(replacement, fixture.output.activeAllocation)
        assertTrue(fixture.output.stoppedTexts.none { it == "new" })
        assertEquals(0, fixture.output.legacyStopCalls)
    }

    @Test
    fun controllerAStopCannotStopControllerBOnSharedOutput() {
        val sharedOutput = OwnerAwareSpeechOutput()
        val controllerA = Fixture(output = sharedOutput, response = "A")
        controllerA.controller.onTranscript("stato")
        val oldStopEntered = CountDownLatch(1)
        val releaseOldStop = CountDownLatch(1)
        sharedOutput.beforeStop = {
            oldStopEntered.countDown()
            check(releaseOldStop.await(5, TimeUnit.SECONDS))
        }
        val oldCaller = thread { controllerA.controller.interrupt() }
        assertTrue(oldStopEntered.await(5, TimeUnit.SECONDS))

        val controllerB = Fixture(output = sharedOutput, response = "B")
        controllerB.controller.onTranscript("stato")
        val requestB = sharedOutput.allocations.last()
        assertEquals("B", requestB.call.text)
        assertSame(requestB, sharedOutput.activeAllocation)
        releaseOldStop.countDown()
        join(oldCaller)

        assertSame(requestB, sharedOutput.activeAllocation)
        assertTrue(sharedOutput.stoppedTexts.none { it == "B" })
        assertEquals(0, sharedOutput.legacyStopCalls)
    }

    @Test
    fun repeatedPttReplacesCurrentInputFence() {
        val fixture = Fixture()
        val token = fixture.controller.onCombadgePressed()!!
        val old = fixture.input.allocations.single()
        assertTrue(old.call.fence())

        val repeated = fixture.controller.onCombadgePressed()!!
        val replacement = fixture.input.allocations.last()

        assertFalse(token == repeated)
        assertFalse(old.call.fence())
        assertTrue(replacement.call.fence())
        assertSame(replacement, fixture.input.activeAllocation)
        assertEquals(2, fixture.input.allocations.size)
    }

    @Test
    fun rejectedTextDoesNotAdvanceTerminalOutputFence() {
        val fixture = Fixture()
        val token = fixture.controller.onTranscript("leggimi la notifica di missing")
        val terminal = fixture.output.allocations.single()
        assertTrue(terminal.call.fence())

        val rejected = fixture.controller.onTranscript("chiama 0212345678")

        assertNull(rejected)
        assertTrue(terminal.call.fence())
        assertSame(terminal, fixture.output.activeAllocation)
        assertEquals(token, fixture.controller.currentSessionToken())
        fixture.output.complete(terminal, SpeechResult.DONE)
        assertNull(fixture.controller.currentSessionToken())
    }

    private fun join(thread: Thread) {
        thread.join(5_000)
        assertFalse("Thread did not finish", thread.isAlive)
    }

    private class Fixture(
        val output: OwnerAwareSpeechOutput = OwnerAwareSpeechOutput(),
        @Volatile var response: String? = null,
    ) {
        val input = OwnerAwareSpeechInput()
        private val store = InMemoryPendingNotificationStore()
        private val directExecutor = Executor { it.run() }
        val directives = mutableListOf<AssistantDirective>()
        @Volatile var gatewayCalls = 0
        val controller: CombadgeController

        init {
            controller = CombadgeController(
                speechInput = input,
                gatewayProvider = AssistantGatewayProvider {
                    AssistantGateway { _, _ ->
                        gatewayCalls += 1
                        val spoken = response
                        if (spoken != null) {
                            AssistantDirective.Speak(spoken)
                        } else {
                            AssistantDirective.DialPhone("0212345678")
                        }
                    }
                },
                directiveHandlerFactory = { speechOutput ->
                    DirectiveHandler { directive ->
                        directives += directive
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
                ioExecutor = directExecutor,
                notificationExecutor = directExecutor,
                callbackExecutor = directExecutor,
            )
        }
    }

    /** Owner-aware at both allocation and stop dispatch; legacy methods are only failure probes. */
    private class OwnerAwareSpeechInput : SpeechInput {
        data class StartCall(
            val owner: Any,
            val fence: () -> Boolean,
            val onTranscript: (String) -> Unit,
            val onPartialTranscript: (String) -> Unit,
            val onError: () -> Unit,
        )

        data class Allocation(val call: StartCall, val generation: Int)

        val calls = Collections.synchronizedList(mutableListOf<StartCall>())
        val allocations = Collections.synchronizedList(mutableListOf<Allocation>())
        val stoppedOwners = Collections.synchronizedList(mutableListOf<Any>())
        @Volatile var activeAllocation: Allocation? = null
            private set
        @Volatile var beforeFence: (() -> Unit)? = null
        @Volatile var afterFence: (() -> Unit)? = null
        @Volatile var beforeStop: (() -> Unit)? = null
        @Volatile var legacyStarts = 0
            private set
        @Volatile var legacyStops = 0
            private set
        private var generation = 0

        override fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit) {
            legacyStarts += 1
        }

        override fun startListening(
            onTranscript: (String) -> Unit,
            onPartialTranscript: (String) -> Unit,
            onError: () -> Unit,
        ) {
            legacyStarts += 1
        }

        override fun startOwned(
            owner: Any,
            fence: () -> Boolean,
            onTranscript: (String) -> Unit,
            onError: () -> Unit,
        ) {
            start(StartCall(owner, fence, onTranscript, {}, onError))
        }

        override fun startOwned(
            owner: Any,
            fence: () -> Boolean,
            onTranscript: (String) -> Unit,
            onPartialTranscript: (String) -> Unit,
            onError: () -> Unit,
        ) {
            start(StartCall(owner, fence, onTranscript, onPartialTranscript, onError))
        }

        private fun start(call: StartCall) {
            calls += call
            consumeBeforeFence()?.invoke()
            if (!call.fence()) return
            consumeAfterFence()?.invoke()
            // Model the platform's second fence check while allocating the raw generation.
            if (!call.fence()) return
            val allocation = Allocation(call, ++generation)
            allocations += allocation
            activeAllocation = allocation
        }

        override fun stopOwned(owner: Any) {
            consumeBeforeStop()?.invoke()
            val current = activeAllocation
            if (current != null && current.call.owner === owner) {
                activeAllocation = null
                stoppedOwners += owner
            }
        }

        override fun stop() {
            legacyStops += 1
            activeAllocation = null
        }

        override fun close() = Unit

        fun emitTranscript(allocation: Allocation, transcript: String) {
            allocation.call.onTranscript(transcript)
        }

        private fun consumeBeforeFence(): (() -> Unit)? {
            val hook = beforeFence
            beforeFence = null
            return hook
        }

        private fun consumeAfterFence(): (() -> Unit)? {
            val hook = afterFence
            afterFence = null
            return hook
        }

        private fun consumeBeforeStop(): (() -> Unit)? {
            val hook = beforeStop
            beforeStop = null
            return hook
        }
    }

    /** Owner-aware output which rechecks fences at allocation and identity at delayed stops. */
    private class OwnerAwareSpeechOutput : SpeechOutput {
        data class SpeakCall(
            val owner: Any,
            val fence: () -> Boolean,
            val text: String,
            val onStart: () -> Unit,
            val onComplete: (SpeechResult) -> Unit,
        )

        data class Allocation(val call: SpeakCall)

        val calls = Collections.synchronizedList(mutableListOf<SpeakCall>())
        val allocations = Collections.synchronizedList(mutableListOf<Allocation>())
        val stoppedTexts = Collections.synchronizedList(mutableListOf<String>())
        @Volatile var activeAllocation: Allocation? = null
            private set
        @Volatile var beforeFence: (() -> Unit)? = null
        @Volatile var afterFence: (() -> Unit)? = null
        @Volatile var beforeStop: (() -> Unit)? = null
        @Volatile var legacySpeakCalls = 0
            private set
        @Volatile var legacyStopCalls = 0
            private set

        override fun speak(text: String) {
            legacySpeakCalls += 1
        }

        override fun speakChecked(
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            legacySpeakCalls += 1
        }

        override fun speakOwned(
            owner: Any,
            fence: () -> Boolean,
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            val call = SpeakCall(owner, fence, text, onStart, onComplete)
            calls += call
            consumeBeforeFence()?.invoke()
            if (!fence()) {
                onComplete(SpeechResult.STOPPED)
                return
            }
            consumeAfterFence()?.invoke()
            if (!fence()) {
                onComplete(SpeechResult.STOPPED)
                return
            }
            val previous = activeAllocation
            if (previous != null) {
                complete(previous, SpeechResult.STOPPED)
            }
            // Replacement callbacks are external code; revalidate before raw allocation.
            if (!fence()) {
                onComplete(SpeechResult.STOPPED)
                return
            }
            val allocation = Allocation(call)
            allocations += allocation
            activeAllocation = allocation
            if (fence()) {
                onStart()
            }
        }

        override fun stopOwned(owner: Any) {
            consumeBeforeStop()?.invoke()
            val current = activeAllocation
            if (current != null && current.call.owner === owner) {
                stoppedTexts += current.call.text
                complete(current, SpeechResult.STOPPED)
            }
        }

        override fun stop() {
            legacyStopCalls += 1
            activeAllocation?.let { complete(it, SpeechResult.STOPPED) }
        }

        fun complete(allocation: Allocation, result: SpeechResult) {
            if (activeAllocation === allocation) {
                activeAllocation = null
            }
            val delivered = if (result != SpeechResult.STOPPED && !allocation.call.fence()) {
                SpeechResult.STOPPED
            } else {
                result
            }
            allocation.call.onComplete(delivered)
        }

        private fun consumeBeforeFence(): (() -> Unit)? {
            val hook = beforeFence
            beforeFence = null
            return hook
        }

        private fun consumeAfterFence(): (() -> Unit)? {
            val hook = afterFence
            afterFence = null
            return hook
        }

        private fun consumeBeforeStop(): (() -> Unit)? {
            val hook = beforeStop
            beforeStop = null
            return hook
        }
    }
}
