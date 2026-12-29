package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionCleanupOwnerTest {
    @Test
    fun terminalCleanupRunsExactlyOnceForTheOwnedSession() {
        val owner = SessionCleanupOwner()
        val token = token(1)
        var cleanups = 0
        owner.replace(token)

        assertTrue(owner.finishIfOwned(token) { cleanups += 1 })
        assertFalse(owner.finishIfOwned(token) { cleanups += 1 })

        assertEquals(1, cleanups)
        assertFalse(owner.owns(token))
    }

    @Test
    fun newSessionSuppressesStaleTerminalAndTimeoutCleanup() {
        val owner = SessionCleanupOwner()
        val stale = token(1)
        val current = token(2)
        var cleanups = 0
        owner.replace(stale)
        owner.replace(current)

        assertFalse(owner.owns(stale))
        assertFalse(owner.finishIfOwned(stale) { cleanups += 1 })
        assertTrue(owner.owns(current))
        assertTrue(owner.finishIfOwned(current) { cleanups += 1 })
        assertEquals(1, cleanups)
    }

    @Test
    fun clearSuppressesPendingCleanup() {
        val owner = SessionCleanupOwner()
        val token = token(1)
        var cleanups = 0
        owner.replace(token)
        owner.clear()

        assertFalse(owner.finishIfOwned(token) { cleanups += 1 })
        assertEquals(0, cleanups)
    }

    @Test
    fun cleanupCanReplaceOwnershipWithoutDeadlockOrBeingClearedAgain() {
        val owner = SessionCleanupOwner()
        val stale = token(1)
        val current = token(2)
        owner.replace(stale)

        assertTrue(owner.finishIfOwned(stale) { owner.replace(current) })

        assertTrue(owner.owns(current))
        assertFalse(owner.owns(stale))
    }

    @Test
    fun backgroundCleanupIsRejectedWithoutChangingOwnership() {
        val owner = SessionCleanupOwner()
        val token = token(1)
        var cleanups = 0
        var failure: Throwable? = null
        owner.replace(token)
        val worker = Thread {
            try {
                owner.finishIfOwned(token) { cleanups += 1 }
            } catch (error: Throwable) {
                failure = error
            }
        }

        worker.start()
        worker.join(5_000)

        assertFalse(worker.isAlive)
        assertTrue(failure is IllegalStateException)
        assertEquals(0, cleanups)
        assertTrue(owner.owns(token))
    }

    private fun token(id: Long) = CombadgeController.SessionToken(id)
}
