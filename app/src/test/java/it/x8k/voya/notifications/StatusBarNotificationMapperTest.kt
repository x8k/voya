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
    fun mapsStableIdAndPrefersBigText() {
        val statusBarNotification = statusBarNotification(
            notification(title = "  Signal  ", text = " Fallback ", bigText = "  Testo esteso  "),
        )

        val mapped = StatusBarNotificationMapper.map(statusBarNotification)

        assertEquals("org.thoughtcrime.securesms:7:1234", mapped?.id)
        assertEquals("org.thoughtcrime.securesms", mapped?.packageName)
        assertEquals("Signal", mapped?.title)
        assertEquals("Testo esteso", mapped?.text)
        assertEquals(1234L, mapped?.postedAt)
    }

    @Test
    fun fallsBackToContentText() {
        val mapped = StatusBarNotificationMapper.map(
            statusBarNotification(notification(title = "Title", text = " Text ")),
        )

        assertEquals("Text", mapped?.text)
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
    private fun statusBarNotification(notification: Notification) = StatusBarNotification(
        "org.thoughtcrime.securesms",
        "org.thoughtcrime.securesms",
        7,
        "tag",
        1000,
        0,
        0,
        notification,
        Process.myUserHandle(),
        1234L,
    )
}
