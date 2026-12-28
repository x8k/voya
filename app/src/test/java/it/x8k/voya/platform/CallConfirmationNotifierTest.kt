package it.x8k.voya.platform

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import it.x8k.voya.CallConfirmationActivity
import it.x8k.voya.R
import it.x8k.voya.core.CallChannel
import it.x8k.voya.core.CallConfirmationRegistry
import it.x8k.voya.core.CallRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CallConfirmationNotifierTest {
    private val context = RuntimeEnvironment.getApplication()
    private val notificationManager = context.getSystemService(NotificationManager::class.java)
    private val registry = CallConfirmationRegistry()
    private val notifier = CallConfirmationNotifier(context, registry)

    @Test
    fun phoneNotificationContainsConfirmationActivityAndNumber() {
        val request = CallRequest(CallChannel.PHONE, "+393331234567")
        notifier.notify(request)

        val notification = shadowOf(notificationManager).allNotifications.single()
        assertEquals(Notification.CATEGORY_CALL, notification.category)
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        assertEquals(CallConfirmationRegistry.DEFAULT_TIMEOUT_MS, notification.timeoutAfter)
        assertEquals(
            context.getString(R.string.call_confirmation_title),
            notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString(),
        )
        assertEquals(
            context.getString(R.string.confirm_phone_message),
            notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        val intent = confirmationIntent(notification)
        assertEquals(CallChannel.PHONE.name, intent.getStringExtra(CallConfirmationActivity.EXTRA_CHANNEL))
        assertEquals("+393331234567", intent.getStringExtra(CallConfirmationActivity.EXTRA_NUMBER))
        assertTrue(registry.isCurrent(token(intent), request))
    }

    @Test
    fun signalNotificationUsesSignalExplanationAndChannel() {
        notifier.notify(CallRequest(CallChannel.SIGNAL, "+393331234567"))

        val notification = shadowOf(notificationManager).allNotifications.single()
        assertEquals(
            context.getString(R.string.confirm_signal_message),
            notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        val intent = confirmationIntent(notification)
        assertEquals(CallChannel.SIGNAL.name, intent.getStringExtra(CallConfirmationActivity.EXTRA_CHANNEL))
        assertEquals("+393331234567", intent.getStringExtra(CallConfirmationActivity.EXTRA_NUMBER))
    }

    @Test
    fun newConfirmationReplacesAndInvalidatesPreviousRequest() {
        val firstRequest = CallRequest(CallChannel.PHONE, "+393331111111")
        val secondRequest = CallRequest(CallChannel.PHONE, "+393332222222")
        notifier.notify(firstRequest)
        val firstIntent = confirmationIntent(shadowOf(notificationManager).allNotifications.single())
        val firstToken = token(firstIntent)

        notifier.notify(secondRequest)

        val notifications = shadowOf(notificationManager).allNotifications
        assertEquals(1, notifications.size)
        val secondIntent = confirmationIntent(notifications.single())
        val secondToken = token(secondIntent)
        assertEquals(
            "+393332222222",
            secondIntent.getStringExtra(CallConfirmationActivity.EXTRA_NUMBER),
        )
        assertNotEquals(firstToken.id, secondToken.id)
        assertFalse(registry.isCurrent(firstToken, firstRequest))
        assertTrue(registry.isCurrent(secondToken, secondRequest))
    }

    private fun token(intent: Intent): CallConfirmationRegistry.Token {
        val id = requireNotNull(intent.getStringExtra(CallConfirmationActivity.EXTRA_REQUEST_ID))
        val requestedAt = intent.getLongExtra(CallConfirmationActivity.EXTRA_REQUESTED_AT, Long.MIN_VALUE)
        assertTrue(requestedAt != Long.MIN_VALUE)
        return CallConfirmationRegistry.Token(id, requestedAt)
    }

    private fun confirmationIntent(notification: Notification): Intent {
        val pendingIntent = notification.contentIntent
        assertNotNull(pendingIntent)
        val intent = shadowOf(pendingIntent).savedIntent
        assertEquals(CallConfirmationActivity::class.java.name, intent.component?.className)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
        return intent
    }
}
