package it.x8k.voya

import android.app.role.RoleManager
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class PermissionsActivityTest {
    private val controllers = mutableListOf<ActivityController<PermissionsActivity>>()

    @After
    fun destroyActivities() {
        controllers.forEach { it.destroy() }
        controllers.clear()
    }

    @Test
    fun notificationButtonOpensNotificationListenerSettings() {
        val activity = launch()

        assertTrue(activity.findViewById<Button>(R.id.notification_settings_button).performClick())

        val intent = shadowOf(activity).nextStartedActivity
        assertNotNull(intent)
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, intent.action)
    }

    @Test
    fun unavailableAssistantRoleShowsExplanationAndOpensVoiceSettings() {
        denyAssistantRole()
        val activity = launch()

        assertTrue(activity.findViewById<Button>(R.id.assistant_role_button).performClick())

        assertEquals(
            activity.getString(R.string.assistant_role_unavailable),
            activity.findViewById<TextView>(R.id.permissions_status_text).text.toString(),
        )
        val intent = shadowOf(activity).nextStartedActivity
        assertNotNull(intent)
        assertEquals(Settings.ACTION_VOICE_INPUT_SETTINGS, intent.action)
    }

    private fun launch(): PermissionsActivity {
        val controller = Robolectric.buildActivity(PermissionsActivity::class.java)
        controllers.add(controller)
        controller.setup()
        return controller.get()
    }

    @Suppress("DEPRECATION")
    private fun denyAssistantRole() {
        val app = RuntimeEnvironment.getApplication()
        val roleManager = app.getSystemService(RoleManager::class.java)
        shadowOf(roleManager).removeAvailableRole(RoleManager.ROLE_ASSISTANT)
        shadowOf(roleManager).removeHeldRole(RoleManager.ROLE_ASSISTANT)
    }
}
