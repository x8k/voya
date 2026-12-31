package it.x8k.voya

import android.Manifest
import android.content.Intent
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import it.x8k.voya.combadge.CombadgeService
import it.x8k.voya.core.CoordinatorFixture
import it.x8k.voya.core.QueuedCoordinatorExecutor
import it.x8k.voya.core.SpeechResult
import it.x8k.voya.core.VoiceActivationSource
import it.x8k.voya.core.VoiceState
import it.x8k.voya.core.driveFixtureToSpeaking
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
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class MainActivityTest {
    private val controllers = mutableListOf<ActivityController<MainActivity>>()
    private lateinit var app: VoyaApplication
    private lateinit var originalContainer: AppContainer
    private lateinit var fixture: CoordinatorFixture

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as VoyaApplication
        originalContainer = app.container
        fixture = CoordinatorFixture()
        app.container = AppContainer(app, fixture.coordinator)
        shadowOf(app).grantPermissions(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    @After
    fun destroyActivities() {
        controllers.toList().forEach { it.destroy() }
        controllers.clear()
        fixture.close()
        app.container = originalContainer
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun homeButtonsOpenTheExpectedPages() {
        val activity = launch()
        assertNull(shadowOf(activity).nextStartedActivity)

        assertOpens(activity, R.id.open_configuration_button, ConfigurationActivity::class.java)
        assertOpens(activity, R.id.open_permissions_button, PermissionsActivity::class.java)
        assertOpens(activity, R.id.open_app_info_button, AppInfoActivity::class.java)
    }

    @Test
    fun stopSpeakingButtonIsAlwaysAvailable() {
        val activity = launch()
        val button = activity.findViewById<Button>(R.id.stop_speaking_button)

        assertNotNull(button)
        assertTrue(button.isEnabled)
        assertEquals(activity.getString(R.string.stop_speaking), button.text.toString())
        assertTrue(button.performClick())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun initialResumeRendersExistingOtherHostSnapshot() {
        val otherHost = fixture.host("other")
        otherHost.activate()!!

        val activity = launch()

        assertEquals(activity.getString(R.string.listening_started), statusText(activity))
        assertEquals(VoiceState.LISTENING, fixture.coordinator.voiceSnapshot().state)
        otherHost.detach()
    }

    @Test
    fun errorStandbyRendersErrorStatus() {
        val activity = launch()
        val otherHost = fixture.host("other")
        otherHost.activate()!!
        fixture.input.commandTranscript("stato")

        fixture.output.finishSpeech(SpeechResult.ERROR)
        idle()

        assertEquals(activity.getString(R.string.voice_state_error), statusText(activity))
        otherHost.detach()
    }

    @Test
    fun queuedOldTerminalCannotOverwriteReplacementListening() {
        val callbacks = QueuedCoordinatorExecutor()
        useFixture(CoordinatorFixture(callbackExecutor = callbacks))
        val activity = launch()
        activity.stopService(Intent(activity, CombadgeService::class.java))
        idle()
        assertFalse(CombadgeService.isRunning)

        assertTrue(activity.findViewById<Button>(R.id.simulate_combadge_button).performClick())
        callbacks.runAll()
        assertEquals(activity.getString(R.string.listening_started), statusText(activity))

        fixture.input.commandTranscript("stato")
        callbacks.runAll()
        assertEquals(activity.getString(R.string.voice_state_speaking), statusText(activity))
        fixture.output.finishSpeech(SpeechResult.DONE)

        // The old natural terminal is now queued. The replacement publishes LISTENING inline
        // before that callback is allowed to run, exactly as in the production executor ordering.
        val replacementHost = fixture.host("replacement")
        replacementHost.activate()!!
        assertEquals(activity.getString(R.string.listening_started), statusText(activity))
        callbacks.runNext()
        idle()

        assertEquals(activity.getString(R.string.listening_started), statusText(activity))
        callbacks.runAll()
        assertEquals(activity.getString(R.string.listening_started), statusText(activity))
        replacementHost.detach()
    }

    @Test
    fun tokenlessReplacementFinishConvergesHomeToAuthoritativeStandby() {
        val callbacks = QueuedCoordinatorExecutor()
        useFixture(CoordinatorFixture(callbackExecutor = callbacks))
        val activity = launch()
        activity.stopService(Intent(activity, CombadgeService::class.java))
        idle()
        assertTrue(activity.findViewById<Button>(R.id.simulate_combadge_button).performClick())
        callbacks.runAll()
        driveFixtureToSpeaking(fixture, callbacks)
        fixture.output.finishSpeech(SpeechResult.DONE)

        val replacementHost = fixture.host("replacement")
        val replacement = replacementHost.activate(VoiceActivationSource.HEADSET)!!
        fixture.acquisition.result(replacement.requestId, false)
        callbacks.runAll()
        idle()

        assertEquals(VoiceState.STANDBY, fixture.coordinator.voiceSnapshot().state)
        assertNull(fixture.coordinator.activeActivation)
        assertEquals(activity.getString(R.string.voice_state_standby), statusText(activity))
    }

    private fun useFixture(newFixture: CoordinatorFixture) {
        fixture.close()
        fixture = newFixture
        app.container = AppContainer(app, fixture.coordinator)
    }

    private fun launch(): MainActivity {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        controllers += controller
        controller.setup()
        idle()
        return controller.get()
    }

    private fun statusText(activity: MainActivity): String =
        activity.findViewById<TextView>(R.id.main_status_text).text.toString()

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun assertOpens(activity: MainActivity, buttonId: Int, target: Class<*>) {
        assertTrue(activity.findViewById<Button>(buttonId).performClick())
        val intent = shadowOf(activity).nextStartedActivity
        assertNotNull(intent)
        assertEquals(target.name, intent.component?.className)
    }
}
