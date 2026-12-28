package it.x8k.voya

import android.app.role.RoleManager
import android.content.Intent
import android.widget.Button
import android.widget.TextView
import it.x8k.voya.core.AssistantContract
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowRoleManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AssistantActivityTest {
    private val controllers = mutableListOf<ActivityController<AssistantActivity>>()
    private val app = RuntimeEnvironment.getApplication() as VoyaApplication

    @After
    fun destroyActivities() {
        controllers.forEach { it.destroy() }
        controllers.clear()
        ShadowRoleManager.reset()
        app.container.notificationWindow.clear()
    }

    @Test
    fun invalidActionFinishesWithoutActivation() {
        val activity = launch("it.x8k.voya.invalid")

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).lastRequestedPermission)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun validActionWithoutAssistantRoleDoesNotRequestMicrophone() {
        denyAssistantRole()

        val activity = launch(AssistantContract.ACTION_ASSIST)

        assertFalse(activity.isFinishing)
        assertEquals(
            activity.getString(R.string.assistant_role_required),
            activity.findViewById<TextView>(R.id.assistant_status_text).text.toString(),
        )
        assertNull(shadowOf(activity).lastRequestedPermission)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun stopSpeakingIsSeparateFromClosingTheSession() {
        denyAssistantRole()

        val activity = launch(AssistantContract.ACTION_ASSIST)
        val stopButton = activity.findViewById<Button>(R.id.assistant_stop_speaking_button)

        assertNotNull(stopButton)
        assertTrue(stopButton.isEnabled)
        assertEquals(activity.getString(R.string.stop_speaking), stopButton.text.toString())
        assertTrue(stopButton.performClick())
        assertFalse(activity.isFinishing)
        assertNull(shadowOf(activity).lastRequestedPermission)
    }

    @Test
    fun repeatedActivationWhilePermissionIsPendingHasNoSideEffects() {
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        val activity = controller.get()
        val firstPermissionRequest = shadowOf(activity).lastRequestedPermission
        assertNotNull(firstPermissionRequest)
        app.container.notificationWindow.open()

        controller.newIntent(
            Intent(app, AssistantActivity::class.java).setAction(AssistantContract.ACTION_ASSIST),
        )

        assertSame(firstPermissionRequest, shadowOf(activity).lastRequestedPermission)
        assertTrue(app.container.notificationWindow.consume())
    }

    private fun launch(action: String): AssistantActivity = launchController(action).get()

    private fun launchController(action: String): ActivityController<AssistantActivity> {
        val intent = Intent(app, AssistantActivity::class.java).setAction(action)
        val controller = Robolectric.buildActivity(AssistantActivity::class.java, intent)
        controllers.add(controller)
        controller.setup()
        return controller
    }

    private fun denyAssistantRole() {
        ShadowRoleManager.reset()
    }

    @Suppress("DEPRECATION")
    private fun grantAssistantRole() {
        val roleManager = app.getSystemService(RoleManager::class.java)
        shadowOf(roleManager).addAvailableRole(RoleManager.ROLE_ASSISTANT)
        shadowOf(roleManager).addHeldRole(RoleManager.ROLE_ASSISTANT)
    }
}
