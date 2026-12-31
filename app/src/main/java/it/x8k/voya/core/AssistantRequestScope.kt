package it.x8k.voya.core

/**
 * Core-owned boundary for one remote gateway execution. Implementations establish any
 * implementation-specific call context in [run]. [cancel] must be idempotent, thread-safe and
 * nonblocking; cancellation is best-effort for the remote peer, while controller fences remain
 * authoritative for late results.
 */
interface AssistantRequestScope {
    fun <T> run(block: () -> T): T
    fun cancel()
}
