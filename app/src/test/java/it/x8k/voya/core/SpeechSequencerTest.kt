package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class SpeechSequencerTest {
    private val output = FakeSpeechOutput()
    private val sequencer = SpeechSequencer(output)

    @Test
    fun speaksItemsSequentiallyAndCompletesAfterLastDone() {
        val results = mutableListOf<SpeechResult>()
        sequencer.speakAll(listOf("uno", "due", "tre"), results::add)
        assertEquals(listOf("uno"), output.texts())

        output.completeLast(SpeechResult.DONE)
        output.completeLast(SpeechResult.DONE)
        assertEquals(listOf("uno", "due", "tre"), output.texts())
        assertEquals(emptyList<SpeechResult>(), results)

        output.completeLast(SpeechResult.DONE)
        assertEquals(listOf(SpeechResult.DONE), results)
    }

    @Test
    fun errorCancelsPendingItemsAndReportsError() {
        val results = mutableListOf<SpeechResult>()
        sequencer.speakAll(listOf("uno", "due"), results::add)

        output.completeLast(SpeechResult.ERROR)

        assertEquals(listOf("uno"), output.texts())
        assertEquals(listOf(SpeechResult.ERROR), results)
    }

    @Test
    fun stoppedResultCancelsPendingItems() {
        val results = mutableListOf<SpeechResult>()
        sequencer.speakAll(listOf("uno", "due"), results::add)

        output.completeLast(SpeechResult.STOPPED)

        assertEquals(listOf("uno"), output.texts())
        assertEquals(listOf(SpeechResult.STOPPED), results)
    }

    @Test
    fun cancelPendingInvalidatesQueueAndLateCallbacks() {
        val results = mutableListOf<SpeechResult>()
        sequencer.speakAll(listOf("uno", "due"), results::add)

        sequencer.cancelPending()
        output.completeLast(SpeechResult.DONE)

        assertEquals(listOf("uno"), output.texts())
        assertEquals(emptyList<SpeechResult>(), results)
    }

    @Test
    fun rejectedFencedControlsLeaveTheCurrentBatchUntouched() {
        val results = mutableListOf<SpeechResult>()
        sequencer.speakAll(listOf("old"), results::add)

        sequencer.cancelPending { false }
        sequencer.speakAllFenced(listOf("new"), { false }, results::add)
        output.completeLast(SpeechResult.DONE)

        assertEquals(listOf("old"), output.texts())
        assertEquals(listOf(SpeechResult.DONE), results)
    }

    @Test
    fun newBatchInvalidatesPreviousBatchCallbacks() {
        val oldResults = mutableListOf<SpeechResult>()
        val newResults = mutableListOf<SpeechResult>()
        sequencer.speakAll(listOf("old one", "old two"), oldResults::add)
        sequencer.speakAll(listOf("new one", "new two"), newResults::add)

        output.requests[0].onComplete(SpeechResult.DONE)
        assertEquals(listOf("old one", "new one"), output.texts())

        output.completeLast(SpeechResult.DONE)
        output.completeLast(SpeechResult.DONE)

        assertEquals(listOf("old one", "new one", "new two"), output.texts())
        assertEquals(emptyList<SpeechResult>(), oldResults)
        assertEquals(listOf(SpeechResult.DONE), newResults)
    }

    @Test
    fun duplicateTerminalCallbackCannotAdvanceOrCancelBatch() {
        val results = mutableListOf<SpeechResult>()
        sequencer.speakAll(listOf("uno", "due"), results::add)
        val first = output.requests.first()

        first.onComplete(SpeechResult.DONE)
        first.onComplete(SpeechResult.DONE)

        assertEquals(listOf("uno", "due"), output.texts())
        assertEquals(emptyList<SpeechResult>(), results)
        output.completeLast(SpeechResult.DONE)
        assertEquals(listOf(SpeechResult.DONE), results)
    }

    @Test
    fun synchronousOutputIsDrainedIteratively() {
        val results = mutableListOf<SpeechResult>()
        output.synchronousResult = SpeechResult.DONE

        sequencer.speakAll(List(5_000) { "item $it" }, results::add)

        assertEquals(5_000, output.requests.size)
        assertEquals(listOf(SpeechResult.DONE), results)
    }

    @Test
    fun synchronousErrorAndThrownFailureCompleteWithError() {
        val synchronousResults = mutableListOf<SpeechResult>()
        output.synchronousResult = SpeechResult.ERROR
        sequencer.speakAll(listOf("uno", "due"), synchronousResults::add)
        assertEquals(listOf("uno"), output.texts())
        assertEquals(listOf(SpeechResult.ERROR), synchronousResults)

        val thrownOutput = FakeSpeechOutput().apply { failure = IllegalStateException("test") }
        val thrownResults = mutableListOf<SpeechResult>()
        SpeechSequencer(thrownOutput).speakAll(listOf("uno"), thrownResults::add)
        assertEquals(listOf(SpeechResult.ERROR), thrownResults)
    }

    @Test
    fun emptyBatchCompletesWithoutSpeech() {
        val results = mutableListOf<SpeechResult>()

        sequencer.speakAll(listOf("", "  "), results::add)

        assertEquals(emptyList<String>(), output.texts())
        assertEquals(listOf(SpeechResult.DONE), results)
    }

    @Test
    fun completionCanStartANewBatch() {
        val newResults = mutableListOf<SpeechResult>()
        sequencer.speakAll(listOf("old")) {
            sequencer.speakAll(listOf("new"), newResults::add)
        }

        output.completeLast(SpeechResult.DONE)
        assertEquals(listOf("old", "new"), output.texts())
        output.completeLast(SpeechResult.DONE)

        assertEquals(listOf(SpeechResult.DONE), newResults)
    }

    @Test
    fun replacementCannotReturnBeforeAnOlderDequeuedSpeak() {
        val blockingOutput = BlockingSpeechOutput()
        val sequencer = SpeechSequencer(blockingOutput)
        val events = blockingOutput.events
        val first = thread { sequencer.speakAll(listOf("old")) }
        await(blockingOutput.entered)
        val returned = CountDownLatch(1)
        val replacement = thread {
            sequencer.speakAll(listOf("new"))
            events += "replacementReturned"
            returned.countDown()
        }

        try {
            assertFalse(returned.await(150, TimeUnit.MILLISECONDS))
        } finally {
            blockingOutput.release.countDown()
            join(first)
            join(replacement)
        }

        assertTrue(events.indexOf("speak:old") >= 0)
        assertTrue(events.indexOf("replacementReturned") > events.indexOf("speak:old"))
        assertEquals(1, events.count { it == "speak:old" })
        assertEquals(1, events.count { it == "speak:new" })
    }

    @Test
    fun cancelCannotReturnBeforeAnOlderDequeuedSpeak() {
        val blockingOutput = BlockingSpeechOutput()
        val sequencer = SpeechSequencer(blockingOutput)
        val events = blockingOutput.events
        val first = thread { sequencer.speakAll(listOf("old")) }
        await(blockingOutput.entered)
        val returned = CountDownLatch(1)
        val cancellation = thread {
            sequencer.cancelPending()
            events += "cancelReturned"
            returned.countDown()
        }

        try {
            assertFalse(returned.await(150, TimeUnit.MILLISECONDS))
        } finally {
            blockingOutput.release.countDown()
            join(first)
            join(cancellation)
        }

        assertEquals(listOf("speak:old", "cancelReturned"), events)
    }

    @Test
    fun replacementCannotReturnBeforeAnOlderDequeuedComplete() {
        val output = FakeSpeechOutput()
        val sequencer = SpeechSequencer(output)
        val events = Collections.synchronizedList(mutableListOf<String>())
        val callbackEntered = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        sequencer.speakAll(listOf("old")) {
            events += "completeStarted"
            callbackEntered.countDown()
            check(releaseCallback.await(5, TimeUnit.SECONDS))
            events += "completeFinished"
        }
        val completion = thread { output.completeLast(SpeechResult.DONE) }
        await(callbackEntered)
        val returned = CountDownLatch(1)
        val replacement = thread {
            sequencer.speakAll(listOf("new"))
            events += "replacementReturned"
            returned.countDown()
        }

        try {
            assertFalse(returned.await(150, TimeUnit.MILLISECONDS))
        } finally {
            releaseCallback.countDown()
            join(completion)
            join(replacement)
        }

        assertTrue(events.indexOf("completeFinished") < events.indexOf("replacementReturned"))
        assertEquals(listOf("old", "new"), output.texts())
        output.completeLast(SpeechResult.DONE)
        assertEquals(1, events.count { it == "completeStarted" })
    }

    @Test
    fun cancelCannotReturnBeforeAnOlderDequeuedComplete() {
        val output = FakeSpeechOutput()
        val sequencer = SpeechSequencer(output)
        val events = Collections.synchronizedList(mutableListOf<String>())
        val callbackEntered = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        sequencer.speakAll(listOf("old")) {
            events += "completeStarted"
            callbackEntered.countDown()
            check(releaseCallback.await(5, TimeUnit.SECONDS))
            events += "completeFinished"
        }
        val completion = thread { output.completeLast(SpeechResult.DONE) }
        await(callbackEntered)
        val returned = CountDownLatch(1)
        val cancellation = thread {
            sequencer.cancelPending()
            events += "cancelReturned"
            returned.countDown()
        }

        try {
            assertFalse(returned.await(150, TimeUnit.MILLISECONDS))
        } finally {
            releaseCallback.countDown()
            join(completion)
            join(cancellation)
        }

        assertEquals(listOf("completeStarted", "completeFinished", "cancelReturned"), events)
        output.completeLast(SpeechResult.DONE)
        assertEquals(1, events.count { it == "completeStarted" })
    }

    @Test
    fun replacementDrainsAfterThrowingCompletionHandsOffConsumer() {
        val fixture = ThrowingCompletion()
        await(fixture.callbackEntered)
        val replacementReturned = CountDownLatch(1)
        val replacement = thread {
            fixture.sequencer.speakAll(listOf("new"))
            replacementReturned.countDown()
        }

        try {
            assertFalse(replacementReturned.await(150, TimeUnit.MILLISECONDS))
        } finally {
            fixture.releaseCallback.countDown()
            join(fixture.completion)
            join(replacement)
        }

        assertEquals("expected callback failure", fixture.failure.get()?.message)
        assertTrue(replacementReturned.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("old", "new"), fixture.output.texts())
        fixture.output.completeLast(SpeechResult.DONE)
    }

    @Test
    fun cancelHandsOffConsumerToWaitingReplacementAfterThrowingCompletion() {
        val fixture = ThrowingCompletion()
        await(fixture.callbackEntered)
        val cancelStarted = CountDownLatch(1)
        val cancelReturned = CountDownLatch(1)
        val cancellation = thread {
            cancelStarted.countDown()
            fixture.sequencer.cancelPending()
            cancelReturned.countDown()
        }
        await(cancelStarted)
        assertFalse(cancelReturned.await(150, TimeUnit.MILLISECONDS))
        val replacementStarted = CountDownLatch(1)
        val replacementReturned = CountDownLatch(1)
        val replacement = thread {
            replacementStarted.countDown()
            fixture.sequencer.speakAll(listOf("new"))
            replacementReturned.countDown()
        }
        await(replacementStarted)

        try {
            assertFalse(replacementReturned.await(150, TimeUnit.MILLISECONDS))
        } finally {
            fixture.releaseCallback.countDown()
            join(fixture.completion)
            join(cancellation)
            join(replacement)
        }

        assertEquals("expected callback failure", fixture.failure.get()?.message)
        assertTrue(cancelReturned.await(5, TimeUnit.SECONDS))
        assertTrue(replacementReturned.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("old", "new"), fixture.output.texts())
        fixture.output.completeLast(SpeechResult.DONE)
    }

    @Test
    fun errorStillHandsOffConsumerToWaitingReplacement() {
        val output = FakeSpeechOutput()
        val sequencer = SpeechSequencer(output)
        val callbackEntered = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        sequencer.speakAll(listOf("old")) {
            callbackEntered.countDown()
            check(releaseCallback.await(5, TimeUnit.SECONDS))
            throw AssertionError("expected error")
        }
        val completion = thread {
            try {
                output.completeLast(SpeechResult.DONE)
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        await(callbackEntered)
        val replacementReturned = CountDownLatch(1)
        val replacement = thread {
            sequencer.speakAll(listOf("new"))
            replacementReturned.countDown()
        }

        try {
            assertFalse(replacementReturned.await(150, TimeUnit.MILLISECONDS))
        } finally {
            releaseCallback.countDown()
            join(completion)
            join(replacement)
        }

        assertTrue(failure.get() is AssertionError)
        assertTrue(replacementReturned.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("old", "new"), output.texts())
        output.completeLast(SpeechResult.DONE)
    }

    @Test
    fun reentrantSpeakAllThenThrowStillDispatchesAcceptedBatch() {
        val output = FakeSpeechOutput()
        val sequencer = SpeechSequencer(output)
        val newResults = mutableListOf<SpeechResult>()
        sequencer.speakAll(listOf("old")) {
            sequencer.speakAll(listOf("new"), newResults::add)
            throw IllegalStateException("expected reentrant failure")
        }

        val failure = assertThrows(IllegalStateException::class.java) {
            output.completeLast(SpeechResult.DONE)
        }

        assertEquals("expected reentrant failure", failure.message)
        assertEquals(listOf("old", "new"), output.texts())
        output.completeLast(SpeechResult.DONE)
        assertEquals(listOf(SpeechResult.DONE), newResults)
    }

    @Test
    fun reentrantThrowChainIsIterativeAndRethrowsFirstFailure() {
        output.synchronousResult = SpeechResult.DONE
        val completed = mutableListOf<Int>()
        lateinit var onComplete: (SpeechResult) -> Unit
        onComplete = {
            val index = completed.size
            completed += index
            if (index < 3_000) {
                sequencer.speakAll(listOf("batch ${index + 1}"), onComplete)
                throw IllegalStateException("expected $index")
            }
        }

        val failure = assertThrows(IllegalStateException::class.java) {
            sequencer.speakAll(listOf("batch 0"), onComplete)
        }

        assertEquals("expected 0", failure.message)
        assertEquals(3_001, output.requests.size)
        assertEquals(3_001, completed.size)
    }

    @Test
    fun synchronousDoneBatchChainsAreTrampolined() {
        output.synchronousResult = SpeechResult.DONE
        val results = mutableListOf<SpeechResult>()
        lateinit var onComplete: (SpeechResult) -> Unit
        onComplete = { result ->
            results += result
            if (results.size < 5_000) {
                sequencer.speakAll(listOf("batch ${results.size}"), onComplete)
            }
        }

        sequencer.speakAll(listOf("batch 0"), onComplete)

        assertEquals(5_000, output.requests.size)
        assertEquals(5_000, results.size)
        assertTrue(results.all { it == SpeechResult.DONE })
    }

    @Test
    fun synchronousErrorBatchChainsAreTrampolined() {
        output.synchronousResult = SpeechResult.ERROR
        val results = mutableListOf<SpeechResult>()
        lateinit var onComplete: (SpeechResult) -> Unit
        onComplete = { result ->
            results += result
            if (results.size < 3_000) {
                sequencer.speakAll(listOf("batch ${results.size}"), onComplete)
            }
        }

        sequencer.speakAll(listOf("batch 0"), onComplete)

        assertEquals(3_000, output.requests.size)
        assertEquals(3_000, results.size)
        assertTrue(results.all { it == SpeechResult.ERROR })
    }

    private inner class ThrowingCompletion {
        val output = FakeSpeechOutput()
        val sequencer = SpeechSequencer(output)
        val callbackEntered = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        val completion: Thread

        init {
            sequencer.speakAll(listOf("old")) {
                callbackEntered.countDown()
                check(releaseCallback.await(5, TimeUnit.SECONDS))
                throw IllegalStateException("expected callback failure")
            }
            completion = thread {
                try {
                    output.completeLast(SpeechResult.DONE)
                } catch (error: Throwable) {
                    failure.set(error)
                }
            }
        }
    }

    private fun await(latch: CountDownLatch) {
        assertTrue("Timed out waiting for latch", latch.await(5, TimeUnit.SECONDS))
    }

    private fun join(thread: Thread) {
        thread.join(5_000)
        assertFalse("Thread did not finish", thread.isAlive)
    }

    private class BlockingSpeechOutput : SpeechOutput {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun speak(text: String) {
            events += "speak:$text"
        }

        override fun speakChecked(
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            events += "speak:$text"
            onStart()
        }
    }

    private class FakeSpeechOutput : SpeechOutput {
        data class Request(
            val text: String,
            val onComplete: (SpeechResult) -> Unit,
        )

        val requests = mutableListOf<Request>()
        var synchronousResult: SpeechResult? = null
        var failure: Exception? = null

        override fun speak(text: String) {
            requests += Request(text) {}
        }

        override fun speakChecked(
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            failure?.let { throw it }
            requests += Request(text, onComplete)
            onStart()
            synchronousResult?.let(onComplete)
        }

        fun texts(): List<String> = requests.map(Request::text)

        fun completeLast(result: SpeechResult) {
            requests.last().onComplete(result)
        }
    }
}
