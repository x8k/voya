package it.x8k.voya

import android.content.Intent
import android.widget.Button
import it.x8k.voya.core.CallChannel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun cancelFinishesWithoutOpeningAnExternalApp() {
        val activity = launch(CallChannel.PHONE.name, "+393331234567")

        assertTrue(activity.findViewById<Button>(R.id.call_cancel_button).performClick())

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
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

    private fun launch(channel: String, number: String): CallConfirmationActivity {
        val app = RuntimeEnvironment.getApplication()
        val intent = Intent(app, CallConfirmationActivity::class.java)
            .putExtra(CallConfirmationActivity.EXTRA_CHANNEL, channel)
            .putExtra(CallConfirmationActivity.EXTRA_NUMBER, number)
        val controller = Robolectric.buildActivity(CallConfirmationActivity::class.java, intent)
        controllers.add(controller)
        controller.setup()
        return controller.get()
    }
}
