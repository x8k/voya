package it.x8k.voya

import android.content.Intent
import android.widget.Button
import it.x8k.voya.core.CallChannel
import it.x8k.voya.core.CallConfirmationRegistry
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
        val token = registry.issue()
        val activity = launch(CallChannel.PHONE.name, "+393331234567", token)

        assertTrue(activity.findViewById<Button>(R.id.call_cancel_button).performClick())

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertFalse(registry.isCurrent(token))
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
        val firstToken = registry.issue()
        val activity = launch(CallChannel.PHONE.name, "+393331111111", firstToken)
        val secondToken = registry.issue()

        assertTrue(activity.findViewById<Button>(R.id.call_confirm_button).performClick())

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertFalse(registry.isCurrent(firstToken))
        assertTrue(registry.isCurrent(secondToken))
    }

    @Test
    fun missingTokenFinishesWithoutBuildingConfirmation() {
        val app = RuntimeEnvironment.getApplication()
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
        token: CallConfirmationRegistry.Token = registry.issue(),
    ): CallConfirmationActivity {
        val intent = Intent(app, CallConfirmationActivity::class.java)
            .putExtra(CallConfirmationActivity.EXTRA_CHANNEL, channel)
            .putExtra(CallConfirmationActivity.EXTRA_NUMBER, number)
            .putExtra(CallConfirmationActivity.EXTRA_REQUEST_ID, token.id)
            .putExtra(CallConfirmationActivity.EXTRA_REQUESTED_AT, token.requestedAt)
        val controller = Robolectric.buildActivity(CallConfirmationActivity::class.java, intent)
        controllers.add(controller)
        controller.setup()
        return controller.get()
    }
}
