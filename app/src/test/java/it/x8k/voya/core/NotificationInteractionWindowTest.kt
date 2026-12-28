package it.x8k.voya.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationInteractionWindowTest {
    private var now = 1_000L
    private val window = NotificationInteractionWindow(now = { now })

    @Test
    fun consumesOnceAtFourSecondsBoundary() {
        window.open()
        now += 4_000L

        assertTrue(window.consume())
        assertFalse(window.consume())
    }

    @Test
    fun rejectsPressAfterFourSeconds() {
        window.open()
        now += 4_001L

        assertFalse(window.consume())
    }

    @Test
    fun newNotificationRenewsWindow() {
        window.open()
        now += 3_000L
        window.open()
        now += 4_000L

        assertTrue(window.consume())
    }

    @Test
    fun clearRejectsPendingInteraction() {
        window.open()
        window.clear()

        assertFalse(window.consume())
    }
}
