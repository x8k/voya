package it.x8k.voya.combadge

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Looper
import it.x8k.voya.AppContainer
import it.x8k.voya.R
import it.x8k.voya.VoyaApplication
import it.x8k.voya.core.CoordinatorFixture
import it.x8k.voya.core.QueuedCoordinatorExecutor
import it.x8k.voya.core.SpeechResult
import it.x8k.voya.core.VoiceActivationSource
import it.x8k.voya.core.VoiceState
import it.x8k.voya.core.driveFixtureToSpeaking
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class CombadgeServiceTest {
    private val controllers = mutableListOf<ServiceController<CombadgeService>>()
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
            Manifest.permission.FOREGROUND_SERVICE,
            Manifest.permission.FOREGROUND_SERVICE_MICROPHONE,
        )
    }

    @After
    fun destroyServices() {
        controllers.toList().forEach { it.destroy() }
        controllers.clear()
        fixture.close()
        app.container = originalContainer
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun staleInterruptAndNonOwningDestroyCannotStopReplacement() {
        val controller = createForegroundService()
        val service = controller.get()
        service.onStartCommand(intent(CombadgeService.ACTION_LISTEN), 0, 2)
        assertNotNull(fixture.coordinator.controller.currentSessionToken())

        val otherHost = fixture.host("other")
        val replacement = otherHost.activate()!!
        val replacementToken = replacement.sessionToken!!
        service.onStartCommand(intent(CombadgeService.ACTION_INTERRUPT), 0, 3)
        assertEquals(replacementToken, fixture.coordinator.controller.currentSessionToken())

        controller.destroy()
        controllers.remove(controller)
        assertEquals(replacementToken, fixture.coordinator.controller.currentSessionToken())
        otherHost.detach()
        assertNull(fixture.coordinator.controller.currentSessionToken())
    }

    @Test
    fun staleSameHostInterruptCannotStopReplacementAndCurrentIntentWorks() {
        val controller = createForegroundService()
        val service = controller.get()
        service.onStartCommand(intent(CombadgeService.ACTION_LISTEN), 0, 2)
        idle()
        val first = fixture.coordinator.activeActivation!!
        val staleInterrupt = currentInterruptIntent(service)

        service.onStartCommand(intent(CombadgeService.ACTION_LISTEN), 0, 3)
        idle()
        val replacement = fixture.coordinator.activeActivation!!
        val replacementToken = replacement.sessionToken!!
        assertTrue(first.requestId != replacement.requestId)
        val currentInterrupt = currentInterruptIntent(service)
        assertTrue(staleInterrupt != currentInterrupt)
        assertEquals(first.requestId, deliveredRequestId(staleInterrupt))
        assertEquals(replacement.requestId, deliveredRequestId(currentInterrupt))

        service.onStartCommand(shadowOf(staleInterrupt).savedIntent, 0, 4)
        idle()

        assertEquals(replacementToken, fixture.coordinator.controller.currentSessionToken())
        assertTrue(replacement.isCurrent())

        service.onStartCommand(shadowOf(currentInterrupt).savedIntent, 0, 5)
        idle()

        assertNull(fixture.coordinator.controller.currentSessionToken())
        assertNull(fixture.coordinator.activeActivation)
    }

    @Test
    fun naturalStandbyLeavesPersistentServiceRunning() {
        val controller = createForegroundService()
        val service = controller.get()
        service.onStartCommand(intent(CombadgeService.ACTION_LISTEN), 0, 2)
        fixture.input.commandTranscript("stato")
        fixture.output.finishSpeech(SpeechResult.DONE)
        idle()

        assertEquals(VoiceState.STANDBY, fixture.coordinator.voiceSnapshot().state)
        assertTrue(CombadgeService.isRunning)
        assertTrue(shadowOf(service).lastForegroundNotificationId == 1001)
        assertNotNull(shadowOf(service).lastForegroundNotification)
    }

    @Test
    fun errorTerminalRendersErrorNotificationText() {
        val controller = createForegroundService()
        val service = controller.get()
        val otherHost = fixture.host("other")
        otherHost.activate()!!
        fixture.input.commandTranscript("stato")

        fixture.output.finishSpeech(SpeechResult.ERROR)
        idle()

        assertEquals(service.getString(R.string.voice_state_error), notificationText(service))
        assertTrue(CombadgeService.isRunning)
        otherHost.detach()
    }

    @Test
    fun queuedOldTerminalCannotOverwriteReplacementNotification() {
        val callbacks = QueuedCoordinatorExecutor()
        useFixture(CoordinatorFixture(callbackExecutor = callbacks))
        val controller = createForegroundService()
        val service = controller.get()
        service.onStartCommand(intent(CombadgeService.ACTION_LISTEN), 0, 2)
        callbacks.runAll()
        fixture.input.commandTranscript("stato")
        callbacks.runAll()
        fixture.output.finishSpeech(SpeechResult.DONE)

        val replacementHost = fixture.host("replacement")
        replacementHost.activate()!!
        idle()
        assertEquals(service.getString(R.string.listening_started), notificationText(service))

        // Run the old natural terminal after the replacement's inline LISTENING snapshot.
        callbacks.runNext()
        idle()
        assertEquals(service.getString(R.string.listening_started), notificationText(service))
        callbacks.runAll()
        assertEquals(service.getString(R.string.listening_started), notificationText(service))
        replacementHost.detach()
    }

    @Test
    fun tokenlessReplacementFinishConvergesNotificationToStandby() {
        val callbacks = QueuedCoordinatorExecutor()
        useFixture(CoordinatorFixture(callbackExecutor = callbacks))
        val controller = createForegroundService()
        val service = controller.get()
        service.onStartCommand(intent(CombadgeService.ACTION_LISTEN), 0, 2)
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
        assertEquals(service.getString(R.string.combadge_notification_text), notificationText(service))
        assertTrue(CombadgeService.isRunning)
    }

    private fun useFixture(newFixture: CoordinatorFixture) {
        fixture.close()
        fixture = newFixture
        app.container = AppContainer(app, fixture.coordinator)
    }

    private fun deliveredRequestId(intent: PendingIntent): Long =
        shadowOf(intent).savedIntent.getLongExtra(
            "it.x8k.voya.extra.ACTIVATION_REQUEST_ID",
            -1L,
        )

    private fun currentInterruptIntent(service: CombadgeService): PendingIntent {
        val manager = service.getSystemService(NotificationManager::class.java)
        val notification = shadowOf(manager).getNotification(1001)
            ?: shadowOf(service).lastForegroundNotification
        return notification.actions.single {
            it.title.toString() == service.getString(R.string.stop_speaking)
        }.actionIntent
    }

    private fun notificationText(service: CombadgeService): String {
        val manager = service.getSystemService(NotificationManager::class.java)
        val notification = shadowOf(manager).getNotification(1001)
            ?: shadowOf(service).lastForegroundNotification
        return notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
    }

    private fun createForegroundService(): ServiceController<CombadgeService> {
        val controller = Robolectric.buildService(CombadgeService::class.java)
        controllers += controller
        controller.create()
        controller.get().onStartCommand(intent(null), 0, 1)
        idle()
        assertTrue(CombadgeService.isRunning)
        assertEquals(1001, shadowOf(controller.get()).lastForegroundNotificationId)
        return controller
    }

    private fun intent(action: String?): Intent =
        Intent(app, CombadgeService::class.java).setAction(action)

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }
}
