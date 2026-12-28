package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingNotificationStoreTest {
    private val store = InMemoryPendingNotificationStore()

    @Test
    fun newStoreIsEmpty() {
        assertNull(store.latest())
        assertFalse(store.hasUnread())
    }

    @Test
    fun saveReplacesLatestAndRestoresUnreadState() {
        store.save(notification("old"))
        store.markRead("old")

        store.save(notification("new"))

        assertEquals("new", store.latest()?.notification?.id)
        assertTrue(store.hasUnread())
    }

    @Test
    fun markReadIgnoresADifferentNotificationId() {
        store.save(notification("current"))

        store.markRead("other")

        assertTrue(store.hasUnread())
        assertEquals(false, store.latest()?.read)
    }

    @Test
    fun markReadAffectsOnlyTheMatchingNotification() {
        store.save(notification("current"))

        store.markRead("current")

        assertFalse(store.hasUnread())
        assertEquals(true, store.latest()?.read)
    }

    @Test
    fun sanitizedTrimsAndLimitsContent() {
        val sanitized = IncomingNotification(
            id = "id",
            packageName = "  example.app  ",
            title = "  ${"T".repeat(600)}  ",
            text = "  ${"X".repeat(50)}  ",
            postedAt = 123L,
        ).sanitized(maxTextLength = 20)

        assertEquals("example.app", sanitized?.packageName)
        assertEquals(500, sanitized?.title?.length)
        assertEquals(20, sanitized?.text?.length)
        assertEquals(123L, sanitized?.postedAt)
    }

    @Test
    fun sanitizedRejectsMissingPackageOrEmptyContent() {
        assertNull(notification("id").copy(packageName = " ").sanitized())
        assertNull(notification("id").copy(title = " ", text = " ").sanitized())
    }

    private fun notification(id: String) = IncomingNotification(
        id = id,
        packageName = "example.app",
        title = "Title",
        text = "Text",
        postedAt = 1L,
    )
}
