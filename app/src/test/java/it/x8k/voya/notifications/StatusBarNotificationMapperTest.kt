package it.x8k.voya.notifications

import android.app.Notification
import android.os.Process
import android.service.notification.StatusBarNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StatusBarNotificationMapperTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun mapsStableIdentityAppLabelAndPrefersBigText() {
        val statusBarNotification = statusBarNotification(
            notification(title = "  Signal  ", text = " Fallback ", bigText = "  Testo esteso  "),
        )

        val mapped = StatusBarNotificationMapper.map(statusBarNotification, "Signal")

        assertEquals(StatusBarNotificationMapper.identity(statusBarNotification).id, mapped?.id)
        assertEquals("org.thoughtcrime.securesms", mapped?.packageName)
        assertEquals("Signal", mapped?.appLabel)
        assertEquals("Signal", mapped?.title)
        assertEquals("Testo esteso", mapped?.text)
        assertEquals(1234L, mapped?.postedAt)
    }

    @Test
    fun identityUsesKeyOtherwisePackageAndId() {
        assertEquals(
            NotificationIdentity("pkg|7|tag|1000", "pkg"),
            StatusBarNotificationMapper.identity("pkg", 7, "pkg|7|tag|1000"),
        )
        assertEquals(
            NotificationIdentity("pkg:7", "pkg"),
            StatusBarNotificationMapper.identity("pkg", 7, null),
        )
        assertEquals(
            NotificationIdentity("pkg:7", "pkg"),
            StatusBarNotificationMapper.identity("pkg", 7, " "),
        )
    }

    @Test
    fun identityDoesNotDependOnPostTime() {
        val first = statusBarNotification(notification("Title", "Text"), postTime = 1234L)
        val updated = statusBarNotification(notification("Title", "Updated"), postTime = 9999L)

        assertEquals(
            StatusBarNotificationMapper.identity(first),
            StatusBarNotificationMapper.identity(updated),
        )
        assertEquals(9999L, StatusBarNotificationMapper.map(updated)?.postedAt)
    }

    @Test
    fun fallsBackToContentTextAndPackageLabel() {
        val mapped = StatusBarNotificationMapper.map(
            statusBarNotification(notification(title = "Title", text = " Text ")),
        )

        assertEquals("Text", mapped?.text)
        assertEquals("org.thoughtcrime.securesms", mapped?.appLabel)
    }

    @Test
    fun blankBigTextFallsBackToFullContentText() {
        val mapped = StatusBarNotificationMapper.map(
            statusBarNotification(notification(title = " ", text = " Full content ", bigText = " ")),
        )

        assertEquals("Full content", mapped?.text)
    }

    @Test
    fun rejectsGroupSummaryAndEmptyContent() {
        val group = notification(title = "Group", text = "Summary")
        group.flags = group.flags or Notification.FLAG_GROUP_SUMMARY

        assertNull(StatusBarNotificationMapper.map(statusBarNotification(group)))
        assertNull(
            StatusBarNotificationMapper.map(
                statusBarNotification(notification(title = " ", text = " ")),
            ),
        )
    }

    private fun notification(title: String, text: String, bigText: String? = null): Notification {
        val builder = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
        if (bigText != null) {
            builder.setStyle(Notification.BigTextStyle().bigText(bigText))
        }
        return builder.build()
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
