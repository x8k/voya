package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.AssistantRequestScope
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal class MistralRequestScope : AssistantRequestScope {
    private val cancelled = AtomicBoolean(false)
    private val call = AtomicReference<MistralCall?>()

    override fun <T> run(block: () -> T): T {
        checkActive()
        val previous = current.get()
        current.set(this)
        try {
            return block()
        } finally {
            if (previous == null) {
                current.remove()
            } else {
                current.set(previous)
            }
        }
    }

    fun <T> runCall(
        newCall: MistralCall,
        block: (MistralCallResponse) -> T,
    ): T {
        register(newCall)
        try {
            checkActive()
            return newCall.execute().use(block)
        } finally {
            unregister(newCall)
        }
    }

    fun checkActive() {
        if (cancelled.get()) {
            throw AssistantException("Mistral request cancelled")
        }
    }

    private fun register(newCall: MistralCall) {
        checkActive()
        if (!call.compareAndSet(null, newCall)) {
            newCall.cancel()
            throw AssistantException("Concurrent Mistral request in the same scope")
        }
        if (cancelled.get()) {
            cancel()
            checkActive()
        }
    }

    private fun unregister(oldCall: MistralCall) {
        call.compareAndSet(oldCall, null)
    }

    override fun cancel() {
        cancelled.set(true)
        call.getAndSet(null)?.cancel()
    }

    internal companion object {
        private val current = ThreadLocal<MistralRequestScope?>()

        fun current(): MistralRequestScope? = current.get()
    }
}
