package it.x8k.voya

import android.os.Looper
import android.widget.Button
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MainActivityTest {
    private val controllers = mutableListOf<ActivityController<MainActivity>>()

    @After
    fun destroyActivities() {
        controllers.forEach { it.destroy() }
        controllers.clear()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun homeButtonsOpenTheExpectedPages() {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        controllers.add(controller)
        controller.setup()
        val activity = controller.get()
        assertNull(shadowOf(activity).nextStartedActivity)

        assertOpens(activity, R.id.open_configuration_button, ConfigurationActivity::class.java)
        assertOpens(activity, R.id.open_permissions_button, PermissionsActivity::class.java)
        assertOpens(activity, R.id.open_app_info_button, AppInfoActivity::class.java)
    }

    @Test
    fun stopSpeakingButtonIsAlwaysAvailable() {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        controllers.add(controller)
        controller.setup()
        val activity = controller.get()
        val button = activity.findViewById<Button>(R.id.stop_speaking_button)

        assertNotNull(button)
        assertTrue(button.isEnabled)
        assertEquals(activity.getString(R.string.stop_speaking), button.text.toString())
        assertTrue(button.performClick())
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun assertOpens(activity: MainActivity, buttonId: Int, target: Class<*>) {
        assertTrue(activity.findViewById<Button>(buttonId).performClick())
        val intent = shadowOf(activity).nextStartedActivity
        assertNotNull(intent)
        assertEquals(target.name, intent.component?.className)
    }
}
