package it.x8k.voya.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallConfirmationRegistryTest {
    private var now = 1_000L
    private var nextId = 0
    private val registry = CallConfirmationRegistry(
        now = { now },
        idGenerator = { "request-${nextId++}" },
    )

    @Test
    fun tokenIsValidThroughTheTimeoutBoundary() {
        val token = registry.issue()
        now += CallConfirmationRegistry.DEFAULT_TIMEOUT_MS
        assertTrue(registry.isCurrent(token))

        now += 1L

        assertFalse(registry.isCurrent(token))
    }

    @Test
    fun newTokenSupersedesThePreviousOne() {
        val first = registry.issue()
        val second = registry.issue()

        assertFalse(registry.isCurrent(first))
        assertTrue(registry.isCurrent(second))
    }

    @Test
    fun consumeInvalidatesTokenAndCannotBeRepeated() {
        val token = registry.issue()

        assertTrue(registry.consume(token))
        assertFalse(registry.isCurrent(token))
        assertFalse(registry.consume(token))
    }

    @Test
    fun clearRejectsTokensFromAPreviousProcess() {
        val token = registry.issue()

        registry.clear()

        assertFalse(registry.isCurrent(token))
        assertFalse(registry.consume(token))
    }

    @Test
    fun expiredTokenCannotBeResurrectedByClockChange() {
        val token = registry.issue()
        now += CallConfirmationRegistry.DEFAULT_TIMEOUT_MS + 1L
        assertFalse(registry.isCurrent(token))

        now = token.requestedAt

        assertFalse(registry.isCurrent(token))
        assertFalse(registry.consume(token))
    }

    @Test
    fun backwardClockInvalidatesTokenFailClosed() {
        val token = registry.issue()
        now -= 1L
        assertFalse(registry.isCurrent(token))

        now += 1L

        assertFalse(registry.isCurrent(token))
    }
}
