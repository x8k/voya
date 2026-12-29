package it.x8k.voya.notifications

import android.app.Notification
import android.os.Process
import android.service.notification.StatusBarNotification
import it.x8k.voya.VoyaApplication
import it.x8k.voya.core.InMemoryPendingNotificationStore
import it.x8k.voya.core.NotificationLookup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNotificationListenerService

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoyaNotificationListenerServiceTest {
    private lateinit var service: VoyaNotificationListenerService
    private lateinit var store: InMemoryPendingNotificationStore

    @Before
    fun setUp() {
        ShadowNotificationListenerService.reset()
        val application = RuntimeEnvironment.getApplication() as VoyaApplication
        store = application.container.store
        store.reconcile(emptyList())
        service = Robolectric.buildService(VoyaNotificationListenerService::class.java).create().get()
    }

    @After
    fun tearDown() {
        store.reconcile(emptyList())
        ShadowNotificationListenerService.reset()
    }

    @Test
    fun postedUpdateUsesStableIdentityAndRemoveDeletesIt() {
        val first = statusBarNotification(notification("First"), postTime = 1L)
        val update = statusBarNotification(notification("Updated"), postTime = 2L)
        val identity = StatusBarNotificationMapper.identity(first)

        service.onNotificationPosted(first)
        service.onNotificationPosted(update)

        assertEquals(1, store.active().size)
        assertEquals(identity.id, store.latest()?.notification?.id)
        assertEquals("Updated", store.latest()?.notification?.text)

        service.onNotificationRemoved(update)
        assertTrue(store.active().isEmpty())
    }

    @Test
    fun emptyUpdateRemovesPreviousContent() {
        val first = statusBarNotification(notification("First"))
        service.onNotificationPosted(first)

        service.onNotificationPosted(statusBarNotification(notification(" ", title = " ")))

        assertTrue(store.active().isEmpty())
    }

    @Test
    fun listenerConnectedReconcilesActiveSnapshotWithoutChangingIdenticalVersions() {
        store.save(
            it.x8k.voya.core.IncomingNotification(
                id = "stale",
                packageName = "example.app",
                title = "Stale",
                text = "Stale",
                postedAt = 1L,
            ),
        )
        val active = statusBarNotification(notification("Active"))
        shadowOf(service).addActiveNotification(active)

        service.onListenerConnected()
        val version = store.latest()?.version
        assertEquals(
            listOf(StatusBarNotificationMapper.identity(active).id),
            store.active().map { it.notification.id },
        )

        service.onListenerConnected()
        assertEquals(version, store.latest()?.version)
    }

    @Test
    fun longContentAndSuffixOnlyUpdateRemainCompleteAndVersioned() {
        val initialText = "x".repeat(5_000)
        service.onNotificationPosted(statusBarNotification(notification(initialText)))
        val match = store.match("title") as NotificationLookup.Unique
        assertEquals(5_000, store.latest()?.notification?.text?.length)

        val updatedText = initialText + " suffix"
        service.onNotificationPosted(statusBarNotification(notification(updatedText)))

        assertEquals(updatedText.length, store.latest()?.notification?.text?.length)
        assertTrue(store.latest()!!.version > match.stored.version)
        assertFalse(store.markRead(match))
    }

    private fun notification(text: String, title: String = "Title"): Notification =
        Notification.Builder(RuntimeEnvironment.getApplication(), "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .build()
            .apply {
                // Robolectric's builder truncates text; the mapper must receive the full extra.
                extras.putCharSequence(Notification.EXTRA_TEXT, text)
            }

    @Suppress("DEPRECATION")
    private fun statusBarNotification(
        notification: Notification,
        postTime: Long = 1234L,
    ) = StatusBarNotification(
        "org.thoughtcrime.securesms",
        "org.thoughtcrime.securesms",
        7,
        "tag",
        1000,
        0,
        0,
        notification,
        Process.myUserHandle(),
        postTime,
    )
}
