package it.x8k.voya

import android.app.NotificationManager
import android.content.Intent
import android.widget.Button
import it.x8k.voya.core.CallChannel
import it.x8k.voya.core.CallConfirmationRegistry
import it.x8k.voya.core.CallRequest
import it.x8k.voya.core.PhoneNumber
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CallConfirmationActivityTest {
    private val controllers = mutableListOf<ActivityController<CallConfirmationActivity>>()
    private val app = RuntimeEnvironment.getApplication() as VoyaApplication
    private val registry = app.container.callConfirmationRegistry
    private val notificationManager = app.getSystemService(NotificationManager::class.java)

    @Before
    fun resetRegistry() {
        registry.clear()
    }

    @After
    fun destroyActivities() {
        controllers.forEach { it.destroy() }
        controllers.clear()
    }

    @Test
    fun phoneOpensDialerOnlyAfterConfirmation() {
        val activity = launch(CallChannel.PHONE.name, "+39 333 123 4567")
        assertNull(shadowOf(activity).nextStartedActivity)

        assertTrue(activity.findViewById<Button>(R.id.call_confirm_button).performClick())

        val intent = shadowOf(activity).nextStartedActivity
        assertNotNull(intent)
        assertEquals(Intent.ACTION_DIAL, intent.action)
        assertEquals("tel:+393331234567", intent.data.toString())
        assertTrue(activity.isFinishing)
    }

    @Test
    fun cancelFinishesWithoutOpeningAnExternalAppAndInvalidatesToken() {
        val request = CallRequest(CallChannel.PHONE, "+393331234567")
        val token = registry.issue(request)
        val activity = launch(CallChannel.PHONE.name, request.number, token)

        assertTrue(activity.findViewById<Button>(R.id.call_cancel_button).performClick())

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertFalse(registry.isCurrent(token, request))
    }

    @Test
    fun signalOpensChatLinkOnlyAfterConfirmation() {
        val activity = launch(CallChannel.SIGNAL.name, "+39 333 123 4567")
        assertNull(shadowOf(activity).nextStartedActivity)

        assertTrue(activity.findViewById<Button>(R.id.call_confirm_button).performClick())

        val intent = shadowOf(activity).nextStartedActivity
        assertNotNull(intent)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("https://signal.me/#p/+393331234567", intent.data.toString())
        assertTrue(activity.isFinishing)
    }

    @Test
    fun localSignalNumberDoesNotOpenAnyLink() {
        val activity = launch(CallChannel.SIGNAL.name, "02 1234 5678")

        assertTrue(activity.findViewById<Button>(R.id.call_confirm_button).performClick())

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun invalidInputFinishesWithoutBuildingConfirmation() {
        val invalidChannel = launch("INVALID", "+393331234567")
        val invalidNumber = launch(CallChannel.PHONE.name, "123")

        assertTrue(invalidChannel.isFinishing)
        assertTrue(invalidNumber.isFinishing)
        assertNull(shadowOf(invalidChannel).nextStartedActivity)
        assertNull(shadowOf(invalidNumber).nextStartedActivity)
    }

    @Test
    fun supersededConfirmationCannotOpenExternalApp() {
        val firstRequest = CallRequest(CallChannel.PHONE, "+393331111111")
        val firstToken = registry.issue(firstRequest)
        val activity = launch(CallChannel.PHONE.name, firstRequest.number, firstToken)
        val secondRequest = CallRequest(CallChannel.PHONE, "+393332222222")
        val secondToken = registry.issue(secondRequest)

        assertTrue(activity.findViewById<Button>(R.id.call_confirm_button).performClick())

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertFalse(registry.isCurrent(firstToken, firstRequest))
        assertTrue(registry.isCurrent(secondToken, secondRequest))
    }

    @Test
    fun mismatchedNumberCannotUseCurrentToken() {
        val request = CallRequest(CallChannel.PHONE, "+393331234567")
        val token = registry.issue(request)

        val activity = launch(CallChannel.PHONE.name, "+393331111111", token)

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertTrue(registry.isCurrent(token, request))
    }

    @Test
    fun notifierToActivityConfirmsNormalizedRequest() {
        val request = CallRequest(CallChannel.PHONE, "+39 333 123 4567")
        app.container.callRequestNotifier.notify(request)
        val activity = launchIntent(currentNotificationIntent())

        assertTrue(activity.findViewById<Button>(R.id.call_confirm_button).performClick())

        val intent = shadowOf(activity).nextStartedActivity
        assertNotNull(intent)
        assertEquals(Intent.ACTION_DIAL, intent.action)
        assertEquals("tel:+393331234567", intent.data.toString())
    }

    @Test
    fun replacedNotificationIntentIsRejected() {
        app.container.callRequestNotifier.notify(
            CallRequest(CallChannel.PHONE, "+393331111111"),
        )
        val oldIntent = currentNotificationIntent()
        app.container.callRequestNotifier.notify(
            CallRequest(CallChannel.PHONE, "+393332222222"),
        )

        val activity = launchIntent(oldIntent)

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun missingTokenFinishesWithoutBuildingConfirmation() {
        val intent = Intent(app, CallConfirmationActivity::class.java)
            .putExtra(CallConfirmationActivity.EXTRA_CHANNEL, CallChannel.PHONE.name)
            .putExtra(CallConfirmationActivity.EXTRA_NUMBER, "+393331234567")
        val controller = Robolectric.buildActivity(CallConfirmationActivity::class.java, intent)
        controllers.add(controller)

        controller.setup()

        assertTrue(controller.get().isFinishing)
        assertNull(shadowOf(controller.get()).nextStartedActivity)
    }

    private fun launch(
        channel: String,
        number: String,
        token: CallConfirmationRegistry.Token? = null,
    ): CallConfirmationActivity {
        val request = runCatching {
            CallRequest(
                CallChannel.valueOf(channel),
                requireNotNull(PhoneNumber.parse(number)).value,
            )
        }.getOrNull()
        val actualToken = token ?: request?.let(registry::issue)
        val intent = Intent(app, CallConfirmationActivity::class.java)
            .putExtra(CallConfirmationActivity.EXTRA_CHANNEL, channel)
            .putExtra(CallConfirmationActivity.EXTRA_NUMBER, number)
        if (actualToken != null) {
            intent.putExtra(CallConfirmationActivity.EXTRA_REQUEST_ID, actualToken.id)
                .putExtra(CallConfirmationActivity.EXTRA_REQUESTED_AT, actualToken.requestedAt)
        }
        return launchIntent(intent)
    }

    private fun currentNotificationIntent(): Intent {
        val notification = shadowOf(notificationManager).allNotifications.single()
        return shadowOf(notification.contentIntent).savedIntent
    }

    private fun launchIntent(intent: Intent): CallConfirmationActivity {
        val controller = Robolectric.buildActivity(CallConfirmationActivity::class.java, intent)
        controllers.add(controller)
        controller.setup()
        return controller.get()
    }
}
