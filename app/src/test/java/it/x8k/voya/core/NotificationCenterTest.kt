package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationCenterTest {
    private val store = InMemoryPendingNotificationStore()
    private val dispatcher = InMemoryNotificationEventDispatcher()
    private val center = NotificationCenter(store, dispatcher, "it.x8k.voya")
    private val events = mutableListOf<NotificationEvent>()

    @Test
    fun storesAndDispatchesSanitizedNotification() {
        dispatcher.addListener(events::add)

        val accepted = center.accept(
            notification.copy(title = "  Signal  ", text = "  Ciao  ", appLabel = " Signal "),
        )

        assertTrue(accepted)
        assertEquals("Signal", store.latest()?.notification?.title)
        assertEquals("Signal", store.latest()?.notification?.appLabel)
        assertEquals("Ciao", store.latest()?.notification?.text)
        assertEquals(listOf<NotificationEvent>(NotificationEvent.Added(store.latest()!!.notification)), events)
        assertTrue(store.hasUnread())
    }

    @Test
    fun identicalAcceptIsNoOpAndUpdateHasSeparateEvent() {
        dispatcher.addListener(events::add)
        center.accept(notification)
        events.clear()

        center.accept(notification)
        assertTrue(events.isEmpty())

        center.accept(notification.copy(text = "Updated"))
        assertEquals(1, events.size)
        assertTrue(events.single() is NotificationEvent.Updated)
        assertEquals("Updated", store.latest()?.notification?.text)
    }

    @Test
    fun ignoresOwnAndEmptyNotifications() {
        assertFalse(center.accept(notification.copy(packageName = "it.x8k.voya")))
        assertFalse(center.accept(notification.copy(title = " ", text = " ")))
        assertEquals(null, store.latest())
    }

    @Test
    fun removalDeletesStableIdentityAndNotifiesListeners() {
        dispatcher.addListener(events::add)
        center.accept(notification)
        events.clear()

        assertTrue(center.remove(notification.id, notification.packageName))

        assertTrue(store.active().isEmpty())
        assertEquals(listOf<NotificationEvent>(NotificationEvent.Removed(notification.id)), events)
        assertFalse(center.remove(notification.id, notification.packageName))
    }

    @Test
    fun reconcileRemovesStaleEntriesAndSkipsIdenticalSnapshot() {
        dispatcher.addListener(events::add)
        center.accept(notification)
        center.accept(notification.copy(id = "other"))
        events.clear()

        assertFalse(center.reconcile(listOf(notification, notification.copy(id = "other"))))
        assertTrue(events.isEmpty())

        assertTrue(center.reconcile(listOf(notification)))
        assertEquals(listOf("signal-1"), store.active().map { it.notification.id })
        assertEquals(listOf<NotificationEvent>(NotificationEvent.Reconciled), events)
    }

    private companion object {
        val notification = IncomingNotification(
            id = "signal-1",
            packageName = "org.thoughtcrime.securesms",
            appLabel = "Signal",
            title = "Signal",
            text = "Ciao",
            postedAt = 1L,
        )
    }
}
