package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CallConfirmationRegistryTest {
    private var now = 1_000L
    private var nextId = 0
    private val registry = CallConfirmationRegistry(
        now = { now },
        idGenerator = { "request-${nextId++}" },
    )
    private val request = CallRequest(CallChannel.PHONE, "+39 333 123 4567")

    @Test
    fun tokenIsValidThroughTheTimeoutBoundary() {
        val token = registry.issue(request)
        now += CallConfirmationRegistry.DEFAULT_TIMEOUT_MS
        assertTrue(registry.isCurrent(token, request))

        now += 1L

        assertFalse(registry.isCurrent(token, request))
    }

    @Test
    fun newTokenSupersedesThePreviousOne() {
        val first = registry.issue(request)
        val second = registry.issue(request)

        assertFalse(registry.isCurrent(first, request))
        assertTrue(registry.isCurrent(second, request))
    }

    @Test
    fun consumeInvalidatesTokenAndCannotBeRepeated() {
        val token = registry.issue(request)

        assertTrue(registry.consume(token, request))
        assertFalse(registry.isCurrent(token, request))
        assertFalse(registry.consume(token, request))
    }

    @Test
    fun clearRejectsTokensFromAPreviousProcess() {
        val token = registry.issue(request)

        registry.clear()

        assertFalse(registry.isCurrent(token, request))
        assertFalse(registry.consume(token, request))
    }

    @Test
    fun expiredTokenCannotBeResurrectedByClockChange() {
        val token = registry.issue(request)
        now += CallConfirmationRegistry.DEFAULT_TIMEOUT_MS + 1L
        assertFalse(registry.isCurrent(token, request))

        now = token.requestedAt

        assertFalse(registry.isCurrent(token, request))
        assertFalse(registry.consume(token, request))
    }

    @Test
    fun backwardClockInvalidatesTokenFailClosed() {
        val token = registry.issue(request)
        now -= 1L
        assertFalse(registry.isCurrent(token, request))

        now += 1L

        assertFalse(registry.isCurrent(token, request))
    }

    @Test
    fun tokenIsBoundToNormalizedChannelAndNumber() {
        val token = registry.issue(request)
        val normalized = CallRequest(CallChannel.PHONE, "+393331234567")
        val otherNumber = CallRequest(CallChannel.PHONE, "+393339999999")
        val otherChannel = CallRequest(CallChannel.SIGNAL, "+393331234567")

        assertTrue(registry.isCurrent(token, normalized))
        assertFalse(registry.isCurrent(token, otherNumber))
        assertFalse(registry.isCurrent(token, otherChannel))
        assertFalse(registry.consume(token, otherNumber))
        assertTrue(registry.isCurrent(token, request))
    }

    @Test
    fun mismatchedRequestStillExpiresStoredToken() {
        val token = registry.issue(request)
        val otherRequest = CallRequest(CallChannel.PHONE, "+393339999999")
        now += CallConfirmationRegistry.DEFAULT_TIMEOUT_MS + 1L
        assertFalse(registry.isCurrent(token, otherRequest))

        now = token.requestedAt

        assertFalse(registry.isCurrent(token, request))
        assertFalse(registry.consume(token, request))
    }

    @Test
    fun freshRegistryRejectsReplayedToken() {
        val token = registry.issue(request)
        val freshRegistry = CallConfirmationRegistry(
            now = { now },
            idGenerator = { "fresh-request" },
        )

        assertFalse(freshRegistry.isCurrent(token, request))
        assertFalse(freshRegistry.consume(token, request))
    }

    @Test
    fun concurrentConsumersHaveExactlyOneWinner() {
        val token = registry.issue(request)
        val executor = Executors.newFixedThreadPool(2)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        try {
            val first = executor.submit(Callable {
                ready.countDown()
                start.await()
                registry.consume(token, request)
            })
            val second = executor.submit(Callable {
                ready.countDown()
                start.await()
                registry.consume(token, request)
            })
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()

            val results = listOf(
                first.get(5, TimeUnit.SECONDS),
                second.get(5, TimeUnit.SECONDS),
            )
            assertEquals(1, results.count { it })
            assertEquals(1, results.count { !it })
        } finally {
            start.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun transactionBlocksConcurrentPublication() {
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val secondEntered = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit(Callable {
                registry.transaction {
                    registry.issue(request)
                    firstEntered.countDown()
                    releaseFirst.await(5, TimeUnit.SECONDS)
                }
            })
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS))
            val second = executor.submit(Callable {
                secondStarted.countDown()
                registry.transaction {
                    secondEntered.countDown()
                    registry.issue(request)
                }
            })
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS))

            assertFalse(secondEntered.await(200, TimeUnit.MILLISECONDS))
            releaseFirst.countDown()

            assertTrue(secondEntered.await(5, TimeUnit.SECONDS))
            first.get(5, TimeUnit.SECONDS)
            second.get(5, TimeUnit.SECONDS)
        } finally {
            releaseFirst.countDown()
            executor.shutdownNow()
        }
    }
}
