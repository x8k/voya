package it.x8k.voya.core

import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Serializes utterances and fences callbacks by batch. The output must replace active audio when
 * a new non-empty batch starts. Cancellation invalidates pending work; the owner stops audio.
 *
 * There is at most one consumer at a time. Control operations invalidate their generation before
 * publishing a barrier, so a caller which is not the consumer cannot return while an older
 * dequeued action is still waiting to be dispatched. Reentrant control operations are applied by
 * the current consumer after the callback returns, which also makes synchronous completion chains
 * iterative.
 */
class SpeechSequencer(
    private val output: SpeechOutput,
) {
    private sealed interface DrainAction {
        data class Speak(val ticket: Long, val text: String) : DrainAction
        data class Complete(
            val ticket: Long,
            val result: SpeechResult,
            val callback: (SpeechResult) -> Unit,
        ) : DrainAction

        data class Barrier(
            val ticket: Long,
            val delivered: CountDownLatch,
            val caller: Thread,
            val waiting: Boolean,
            var handoff: Boolean = false,
        ) : DrainAction
    }

    private class Control(
        val barrier: DrainAction.Barrier,
        val becomeConsumer: Boolean,
        val waitForBarrier: Boolean,
    )

    private val lock = Any()
    private var generation = 0L
    private var queue = ArrayDeque<String>()
    private var completion: ((SpeechResult) -> Unit)? = null
    private var completionResult = SpeechResult.DONE
    private var activeTicket: Long? = null
    private val barriers = ArrayDeque<DrainAction.Barrier>()
    private var consumer: Thread? = null

    fun speakAll(
        texts: List<String>,
        onComplete: (SpeechResult) -> Unit = {},
    ) = speakAllFenced(texts, { true }, onComplete)

    /**
     * Admits a batch only when [fence] is true inside the sequencer lock. The fence must be a
     * nonblocking volatile/atomic state check; rejected work never invokes its completion callback.
     */
    fun speakAllFenced(
        texts: List<String>,
        fence: () -> Boolean,
        onComplete: (SpeechResult) -> Unit = {},
    ) {
        val utterances = texts.filter(String::isNotBlank)
        enqueueControl({
            queue = ArrayDeque(utterances)
            completion = onComplete
            completionResult = SpeechResult.DONE
            activeTicket = null
        }, fence)
    }

    fun cancelPending() = cancelPending { true }

    /** Atomically revalidates [fence] with the generation change, using the same contract. */
    fun cancelPending(fence: () -> Boolean) {
        enqueueControl({
            queue.clear()
            completion = null
            completionResult = SpeechResult.DONE
            activeTicket = null
        }, fence)
    }

    /**
     * Applies a generation change while holding [lock], then either consumes it or waits until the
     * existing consumer has passed the barrier. The generation change itself is deliberately done
     * before waiting: a reentrant caller must invalidate old work even though it cannot wait for
     * itself.
     */
    private fun enqueueControl(
        update: () -> Unit,
        fence: () -> Boolean,
    ) {
        val currentThread = Thread.currentThread()
        val control = synchronized(lock) {
            if (!fence()) {
                null
            } else {
                generation += 1
                val ticket = generation
                update()
                val owner = consumer
                val barrier = DrainAction.Barrier(
                    ticket,
                    CountDownLatch(1),
                    currentThread,
                    waiting = owner != null && owner !== currentThread,
                )
                barriers.addLast(barrier)
                when {
                    owner == null -> {
                        consumer = currentThread
                        Control(barrier, becomeConsumer = true, waitForBarrier = false)
                    }
                    owner === currentThread -> {
                        Control(barrier, becomeConsumer = false, waitForBarrier = false)
                    }
                    else -> {
                        Control(barrier, becomeConsumer = false, waitForBarrier = true)
                    }
                }
            }
        } ?: return
        when {
            control.becomeConsumer -> consumeLoop()
            control.waitForBarrier -> {
                awaitBarrier(control.barrier.delivered)
                val takeOwnership = synchronized(lock) {
                    control.barrier.handoff && consumer === currentThread
                }
                if (takeOwnership) {
                    // The previous consumer failed. Drain before returning so this control
                    // operation cannot leave its requested work without an owner.
                    consumeLoop()
                }
            }
        }
    }

    private fun awaitBarrier(barrier: CountDownLatch) {
        var interrupted = false
        while (true) {
            try {
                barrier.await()
                break
            } catch (_: InterruptedException) {
                // A control operation is a barrier even when its caller is interrupted.
                interrupted = true
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt()
        }
    }

    private fun drain() {
        val currentThread = Thread.currentThread()
        val becomeConsumer = synchronized(lock) {
            if (consumer != null) {
                false
            } else {
                consumer = currentThread
                true
            }
        }
        if (becomeConsumer) {
            consumeLoop()
        }
    }

    private fun consumeLoop() {
        var firstFailure: Exception? = null
        try {
            while (true) {
                when (val action = nextAction()) {
                    null -> break
                    is DrainAction.Barrier -> action.delivered.countDown()
                    is DrainAction.Speak -> {
                        try {
                            speak(action)
                        } catch (error: Exception) {
                            if (firstFailure == null) firstFailure = error
                        }
                    }
                    is DrainAction.Complete -> {
                        try {
                            complete(action)
                        } catch (error: Exception) {
                            if (firstFailure == null) firstFailure = error
                        }
                    }
                }
            }
        } finally {
            handOffAbandonedConsumer()
        }
        // Accepted reentrant work has drained and ownership was released normally. Preserve the
        // original failure without recursively draining from the callback which threw it.
        firstFailure?.let { throw it }
    }

    /**
     * Transfers ownership after an exceptional exit instead of releasing waiters without a
     * consumer. The selected caller drains after its latch opens; all external work remains
     * outside [lock]. Normal exits have already released or replaced ownership in nextAction.
     */
    private fun handOffAbandonedConsumer() {
        val currentThread = Thread.currentThread()
        val handoff = synchronized(lock) {
            if (consumer !== currentThread) {
                null
            } else {
                val next = barriers.firstOrNull { it.waiting }
                if (next == null) {
                    consumer = null
                    null
                } else {
                    consumer = next.caller
                    next.handoff = true
                    next
                }
            }
        }
        handoff?.delivered?.countDown()
    }

    /**
     * Returns the next action without calling external code. Barriers take precedence over new
     * work, and an outstanding asynchronous utterance stops the consumer until its callback or a
     * replacement arrives.
     */
    private fun nextAction(): DrainAction? = synchronized(lock) {
        if (barriers.isNotEmpty()) {
            return@synchronized barriers.removeFirst()
        }

        val ticket = generation
        val active = activeTicket
        if (active != null) {
            if (active == ticket) {
                consumer = null
                return@synchronized null
            }
            activeTicket = null
        }

        if (queue.isNotEmpty()) {
            activeTicket = ticket
            return@synchronized DrainAction.Speak(ticket, queue.removeFirst())
        }

        val callback = completion
        if (callback != null) {
            completion = null
            return@synchronized DrainAction.Complete(ticket, completionResult, callback)
        }

        consumer = null
        null
    }

    private fun speak(pending: DrainAction.Speak) {
        // The consumer serializes this check with control barriers. A non-reentrant replacement
        // cannot pass its barrier until this dispatch has returned; a reentrant one changes the
        // ticket and is observed by the callback fence below.
        val current = synchronized(lock) {
            pending.ticket == generation && activeTicket == pending.ticket
        }
        if (!current) {
            return
        }

        val once = AtomicBoolean(false)
        val callback: (SpeechResult) -> Unit = { result ->
            complete(pending.ticket, once, result)
        }
        try {
            output.speakChecked(pending.text, onStart = {}, onComplete = callback)
        } catch (_: Exception) {
            callback(SpeechResult.ERROR)
        }
    }

    private fun complete(pending: DrainAction.Complete) {
        // Complete is an action too: it may have been dequeued before a replacement/cancel won the
        // generation race, so never invoke its callback without checking the ticket at dispatch.
        val current = synchronized(lock) { pending.ticket == generation }
        if (current) {
            pending.callback(pending.result)
        }
    }

    private fun complete(ticket: Long, once: AtomicBoolean, result: SpeechResult) {
        if (!once.compareAndSet(false, true)) {
            return
        }
        val shouldDrain = synchronized(lock) {
            if (ticket != generation || activeTicket != ticket) {
                return@synchronized false
            }
            activeTicket = null
            if (result == SpeechResult.DONE) {
                completionResult = SpeechResult.DONE
            } else {
                queue.clear()
                completionResult = result
            }
            true
        }
        if (shouldDrain) {
            // If another consumer is dispatching, it will observe this state on its next iteration.
            // Otherwise this callback thread becomes the iterative consumer.
            drain()
        }
    }
}
