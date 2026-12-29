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
        assertTrue(store.active().isEmpty())
    }

    @Test
    fun activeSnapshotsAreNewestFirstAndIndependent() {
        store.save(notification("old", postedAt = 1L))
        store.save(notification("new", postedAt = 2L))

        val snapshot = store.active().toMutableList()
        snapshot.clear()

        assertEquals(listOf("new", "old"), store.active().map { it.notification.id })
        assertEquals("new", store.latest()?.notification?.id)
        assertTrue(store.hasUnread())
    }

    @Test
    fun identicalSaveIsNoOpAndContentUpdateInvalidatesReadState() {
        store.save(notification("current"))
        val match = store.match("example") as NotificationLookup.Unique
        assertTrue(store.markRead(match))
        val readVersion = store.latest()?.version

        assertEquals(NotificationSaveResult.UNCHANGED, store.save(notification("current")))
        assertEquals(readVersion, store.latest()?.version)
        assertTrue(store.latest()?.read == true)

        assertEquals(
            NotificationSaveResult.UPDATED,
            store.save(notification("current", text = "Updated", postedAt = 2L)),
        )
        assertTrue(store.latest()?.version != readVersion)
        assertFalse(store.latest()?.read == true)
    }

    @Test
    fun timestampOnlyUpdatePreservesReadState() {
        store.save(notification("current"))
        val match = store.match("example") as NotificationLookup.Unique
        store.markRead(match)

        store.save(notification("current", postedAt = 99L))

        assertTrue(store.latest()?.read == true)
    }

    @Test
    fun updateMovesNotificationToNewestPosition() {
        store.save(notification("first"))
        store.save(notification("second"))

        store.save(notification("first", text = "Updated"))

        assertEquals(listOf("first", "second"), store.active().map { it.notification.id })
    }

    @Test
    fun markReadRequiresCurrentVersion() {
        store.save(notification("current"))
        val match = store.match("example") as NotificationLookup.Unique
        store.save(notification("current", text = "Updated"))

        assertFalse(store.markRead(match))
        assertFalse(store.latest()?.read == true)
    }

    @Test
    fun markReadRequiresNotificationToRemainActive() {
        store.save(notification("current"))
        val match = store.match("example") as NotificationLookup.Unique
        store.remove("current")

        assertFalse(store.markRead(match))
        assertNull(store.latest())
    }

    @Test
    fun markReadRevalidatesUniqueness() {
        store.save(notification("first", appLabel = "Signal"))
        val match = store.match("signal") as NotificationLookup.Unique
        store.save(notification("second", appLabel = "Signal"))

        assertEquals(NotificationLookup.Ambiguous, store.match("signal"))
        assertFalse(store.markRead(match))
        assertTrue(store.active().none { it.read })
    }

    @Test
    fun markReadSucceedsOnlyOnceForUniqueCurrentMatch() {
        store.save(notification("current", appLabel = "Email"))
        val match = store.match("e-mail") as NotificationLookup.Unique

        assertTrue(store.markRead(match))
        assertFalse(store.markRead(match))
        assertTrue(store.latest()?.read == true)
        assertFalse(store.hasUnread())
    }

    @Test
    fun matchingUsesAppTitleAndPackageButNotPrivateText() {
        store.save(
            notification(
                "current",
                appLabel = "Email",
                title = "Messaggio",
                text = "Contenuto segreto",
                packageName = "example.mail",
            ),
        )

        assertTrue(store.match("e-mail") is NotificationLookup.Unique)
        assertTrue(store.match("messaggio") is NotificationLookup.Unique)
        assertTrue(store.match("example.mail") is NotificationLookup.Unique)
        assertEquals(NotificationLookup.NotFound, store.match("segreto"))
        assertEquals(NotificationLookup.NotFound, store.match(" "))
    }

    @Test
    fun capacityEvictsOldestVersion() {
        val bounded = InMemoryPendingNotificationStore(capacity = 2)
        bounded.save(notification("first"))
        bounded.save(notification("second"))
        bounded.save(notification("third"))

        assertEquals(listOf("third", "second"), bounded.active().map { it.notification.id })
    }

    @Test
    fun reconcileAddsUpdatesAndRemovesWithoutChangingIdenticalEntries() {
        store.save(notification("first"))
        store.save(notification("second"))
        val second = store.active().first { it.notification.id == "second" }

        assertFalse(store.reconcile(listOf(notification("first"), notification("second"))))
        assertEquals(second, store.active().first { it.notification.id == "second" })

        assertTrue(store.reconcile(listOf(notification("second"))))
        assertEquals(listOf("second"), store.active().map { it.notification.id })

        assertTrue(store.reconcile(emptyList()))
        assertTrue(store.active().isEmpty())
    }

    @Test
    fun sanitizedTrimsContentAndDefaultsAppLabel() {
        val sanitized = IncomingNotification(
            id = " id ",
            packageName = "  example.app  ",
            title = "  ${"T".repeat(600)}  ",
            text = "  ${"X".repeat(50)}  ",
            postedAt = 123L,
            appLabel = " ",
        ).sanitized(maxTextLength = 20)

        assertEquals("id", sanitized?.id)
        assertEquals("example.app", sanitized?.packageName)
        assertEquals("example.app", sanitized?.appLabel)
        assertEquals(600, sanitized?.title?.length)
        assertEquals(20, sanitized?.text?.length)
        assertEquals(123L, sanitized?.postedAt)
    }

    @Test
    fun sanitizedDefaultsPreserveLongTitleTextAndAppLabel() {
        val sanitized = notification(
            "id",
            appLabel = "A".repeat(600),
            title = "T".repeat(600),
            text = "X".repeat(5_000),
        ).sanitized()

        assertEquals(600, sanitized?.appLabel?.length)
        assertEquals(600, sanitized?.title?.length)
        assertEquals(5_000, sanitized?.text?.length)
    }

    @Test
    fun sanitizedRejectsMissingIdentityPackageOrContent() {
        assertNull(notification("id").copy(id = " ").sanitized())
        assertNull(notification("id").copy(packageName = " ").sanitized())
        assertNull(notification("id").copy(title = " ", text = " ").sanitized())
    }

    private fun notification(
        id: String,
        packageName: String = "example.app",
        appLabel: String = "Example",
        title: String = "Title",
        text: String = "Text",
        postedAt: Long = 1L,
    ) = IncomingNotification(
        id = id,
        packageName = packageName,
        appLabel = appLabel,
        title = title,
        text = text,
        postedAt = postedAt,
    )
}
