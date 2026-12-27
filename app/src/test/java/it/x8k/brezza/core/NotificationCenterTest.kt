package it.x8k.brezza.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationCenterTest {
    private val store = InMemoryPendingNotificationStore()
    private val dispatcher = InMemoryNotificationEventDispatcher()
    private val center = NotificationCenter(store, dispatcher, "it.x8k.brezza")

    @Test
    fun storesAndDispatchesSanitizedNotification() {
        val received = mutableListOf<IncomingNotification>()
        dispatcher.addListener { received.add(it) }

        val accepted = center.accept(notification.copy(title = "  Signal  ", text = "  Ciao  "))

        assertTrue(accepted)
        assertEquals("Signal", store.latest()?.notification?.title)
        assertEquals("Ciao", received.single().text)
        assertTrue(store.hasUnread())
    }

    @Test
    fun ignoresOwnAndEmptyNotifications() {
        assertFalse(center.accept(notification.copy(packageName = "it.x8k.brezza")))
        assertFalse(center.accept(notification.copy(title = " ", text = " ")))
        assertEquals(null, store.latest())
    }

    @Test
    fun readUseCaseMarksNotificationAndFormatsSpeech() {
        center.accept(notification)

        val read = ReadLatestNotificationUseCase(store).execute()!!

        assertFalse(store.hasUnread())
        assertTrue(store.latest()?.read == true)
        assertEquals(
            "Notifica da Signal. Ciao",
            NotificationSpeechFormatter().format(read),
        )
    }

    private companion object {
        val notification = IncomingNotification(
            id = "signal-1",
            packageName = "org.thoughtcrime.securesms",
            title = "Signal",
            text = "Ciao",
            postedAt = 1L,
        )
    }
}
