package it.x8k.voya.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationHistoryTest {
    @Test
    fun historyIsIsolatedBySessionAndModeAndClearRemovesBothModes() {
        val history = ConversationHistory(capacity = 4)
        val first = CombadgeController.SessionToken(1)
        val second = CombadgeController.SessionToken(2)
        history.append(
            first,
            ConversationMode.CHAT,
            ConversationTurn(ConversationRole.USER, "chat"),
            ConversationTurn(ConversationRole.ASSISTANT, "chat answer"),
        )
        history.append(
            first,
            ConversationMode.SEARCH,
            ConversationTurn(ConversationRole.USER, "query"),
            ConversationTurn(ConversationRole.ASSISTANT, "answer"),
        )
        history.append(
            second,
            ConversationMode.SEARCH,
            ConversationTurn(ConversationRole.USER, "other"),
            ConversationTurn(ConversationRole.ASSISTANT, "other answer"),
        )

        assertEquals(
            listOf("chat", "chat answer"),
            history.snapshot(first, ConversationMode.CHAT).map { it.text },
        )
        assertEquals(
            listOf("query", "answer"),
            history.snapshot(first, ConversationMode.SEARCH).map { it.text },
        )
        assertEquals(
            listOf("other", "other answer"),
            history.snapshot(second, ConversationMode.SEARCH).map { it.text },
        )

        history.clear(first)

        assertTrue(history.snapshot(first, ConversationMode.CHAT).isEmpty())
        assertTrue(history.snapshot(first, ConversationMode.SEARCH).isEmpty())
        assertEquals(2, history.snapshot(second, ConversationMode.SEARCH).size)
    }

    @Test
    fun exchangeAppendIsAtomicAndCapacityKeepsNewestCompleteTurns() {
        val history = ConversationHistory(capacity = 4)
        val token = CombadgeController.SessionToken(1)
        val start = CountDownLatch(1)
        val firstSnapshot = CountDownLatch(1)
        val running = AtomicBoolean(true)
        val invalidSnapshot = AtomicBoolean(false)
        val reader = thread {
            start.await(5, TimeUnit.SECONDS)
            while (running.get()) {
                val size = history.snapshot(token, ConversationMode.SEARCH).size
                firstSnapshot.countDown()
                if (size > 4 || size % 2 != 0) {
                    invalidSnapshot.set(true)
                }
            }
        }
        start.countDown()
        assertTrue(firstSnapshot.await(5, TimeUnit.SECONDS))

        repeat(500) { index ->
            history.append(
                token,
                ConversationMode.SEARCH,
                ConversationTurn(ConversationRole.USER, "q$index"),
                ConversationTurn(ConversationRole.ASSISTANT, "a$index"),
            )
        }
        running.set(false)
        reader.join(5_000)

        assertFalse(reader.isAlive)
        assertFalse(invalidSnapshot.get())
        assertEquals(
            listOf("q498", "a498", "q499", "a499"),
            history.snapshot(token, ConversationMode.SEARCH).map { it.text },
        )
    }

    @Test
    fun oddCapacityKeepsOnlyTheNewestCompleteExchange() {
        val history = ConversationHistory(capacity = 3, maxCharsPerTurn = 100, maxTotalChars = 200)
        val token = CombadgeController.SessionToken(1)
        history.append(
            token,
            ConversationMode.SEARCH,
            ConversationTurn(ConversationRole.USER, "q1"),
            ConversationTurn(ConversationRole.ASSISTANT, "a1"),
        )
        history.append(
            token,
            ConversationMode.SEARCH,
            ConversationTurn(ConversationRole.USER, "q2"),
            ConversationTurn(ConversationRole.ASSISTANT, "a2"),
        )

        assertEquals(
            listOf("q2", "a2"),
            history.snapshot(token, ConversationMode.SEARCH).map { it.text },
        )
    }

    @Test
    fun aggregateBudgetEvictsOldestCompleteExchange() {
        val history = ConversationHistory(capacity = 20, maxCharsPerTurn = 60, maxTotalChars = 120)
        val token = CombadgeController.SessionToken(1)
        history.append(
            token,
            ConversationMode.SEARCH,
            ConversationTurn(ConversationRole.USER, "u".repeat(60)),
            ConversationTurn(ConversationRole.ASSISTANT, "a".repeat(60)),
        )
        history.append(
            token,
            ConversationMode.SEARCH,
            ConversationTurn(ConversationRole.USER, "v".repeat(60)),
            ConversationTurn(ConversationRole.ASSISTANT, "b".repeat(60)),
        )

        assertEquals(
            listOf("v".repeat(60), "b".repeat(60)),
            history.snapshot(token, ConversationMode.SEARCH).map { it.text },
        )
    }

    @Test
    fun oversizedExchangeIsNotRetained() {
        val history = ConversationHistory(capacity = 20, maxCharsPerTurn = 10, maxTotalChars = 20)
        val token = CombadgeController.SessionToken(1)

        val recorded = history.append(
            token,
            ConversationMode.SEARCH,
            ConversationTurn(ConversationRole.USER, "12345678901"),
            ConversationTurn(ConversationRole.ASSISTANT, "answer"),
        )

        assertFalse(recorded)
        assertTrue(history.snapshot(token, ConversationMode.SEARCH).isEmpty())
    }

    @Test
    fun snapshotIsNotALiveView() {
        val history = ConversationHistory()
        val token = CombadgeController.SessionToken(1)
        val snapshot = history.snapshot(token, ConversationMode.SEARCH)

        history.append(
            token,
            ConversationMode.SEARCH,
            ConversationTurn(ConversationRole.USER, "query"),
            ConversationTurn(ConversationRole.ASSISTANT, "answer"),
        )

        assertTrue(snapshot.isEmpty())
        assertEquals(2, history.snapshot(token, ConversationMode.SEARCH).size)
    }
}
