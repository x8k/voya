package it.x8k.voya.core

import java.util.UUID

class CallConfirmationRegistry(
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MS,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    data class Token(
        val id: String,
        val requestedAt: Long,
    )

    private data class Entry(
        val token: Token,
        val request: CallRequest,
    )

    private var latest: Entry? = null

    init {
        require(timeoutMillis >= 0L) { "Timeout must not be negative" }
    }

    @Synchronized
    fun <T> transaction(block: () -> T): T = block()

    @Synchronized
    fun issue(request: CallRequest): Token {
        val token = Token(idGenerator(), now())
        require(token.id.isNotBlank()) { "Confirmation id must not be blank" }
        latest = Entry(token, request.normalized())
        return token
    }

    @Synchronized
    fun isCurrent(token: Token, request: CallRequest): Boolean {
        val current = latest ?: return false
        val elapsed = now() - current.token.requestedAt
        if (elapsed < 0L || elapsed > timeoutMillis) {
            latest = null
            return false
        }
        return current.token == token && current.request == request.normalized()
    }

    @Synchronized
    fun consume(token: Token, request: CallRequest): Boolean {
        if (!isCurrent(token, request)) {
            return false
        }
        latest = null
        return true
    }

    @Synchronized
    fun invalidate(token: Token) {
        if (latest?.token == token) {
            latest = null
        }
    }

    @Synchronized
    fun clear() {
        latest = null
    }

    private fun CallRequest.normalized(): CallRequest =
        CallRequest(channel, requireNotNull(PhoneNumber.parse(number)).value)

    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000L
    }
}
