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

    private var latest: Token? = null

    init {
        require(timeoutMillis >= 0L) { "Timeout must not be negative" }
    }

    @Synchronized
    fun issue(): Token {
        val token = Token(idGenerator(), now())
        require(token.id.isNotBlank()) { "Confirmation id must not be blank" }
        latest = token
        return token
    }

    @Synchronized
    fun isCurrent(token: Token): Boolean {
        if (latest != token) {
            return false
        }
        val elapsed = now() - token.requestedAt
        if (elapsed < 0L || elapsed > timeoutMillis) {
            latest = null
            return false
        }
        return true
    }

    @Synchronized
    fun consume(token: Token): Boolean {
        if (!isCurrent(token)) {
            return false
        }
        latest = null
        return true
    }

    @Synchronized
    fun invalidate(token: Token) {
        if (latest == token) {
            latest = null
        }
    }

    @Synchronized
    fun clear() {
        latest = null
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000L
    }
}
