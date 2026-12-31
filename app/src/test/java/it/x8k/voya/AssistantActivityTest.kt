package it.x8k.voya

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import it.x8k.voya.core.AssistantContract
import it.x8k.voya.core.CoordinatorFixture
import it.x8k.voya.core.FakeCoordinatorSpeechOutput
import it.x8k.voya.core.ImmediateTimeoutScheduler
import it.x8k.voya.core.QueuedCoordinatorExecutor
import it.x8k.voya.core.SpeechResult
import it.x8k.voya.core.VoiceActivationSource
import it.x8k.voya.core.VoiceHostRegistration
import it.x8k.voya.core.VoiceState
import it.x8k.voya.core.VoiceTerminalCause
import it.x8k.voya.core.VoiceTimeoutPolicy
import it.x8k.voya.core.driveFixtureToSpeaking
import java.util.concurrent.Executor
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
import org.robolectric.shadows.ShadowRoleManager
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class AssistantActivityTest {
    private val controllers = mutableListOf<ActivityController<AssistantActivity>>()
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
        ShadowRoleManager.reset()
    }

    @After
    fun destroyActivities() {
        controllers.toList().forEach { it.destroy() }
        controllers.clear()
        fixture.close()
        app.container = originalContainer
        ShadowRoleManager.reset()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun invalidActionFinishesWithoutActivation() {
        val activity = launch("it.x8k.voya.invalid")

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).lastRequestedPermission)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertTrue(fixture.acquisition.starts.isEmpty())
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
        assertTrue(fixture.acquisition.starts.isEmpty())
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
    fun doubleOnNewIntentFencesLateOldSuccessAndFailure() {
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        val activity = controller.get()
        controller.newIntent(activationIntent(AssistantContract.ACTION_VOICE_COMMAND))
        idle()
        assertEquals(listOf(1L, 2L), fixture.acquisition.starts)

        fixture.acquisition.result(1L, true)
        idle()
        assertNull(fixture.coordinator.controller.currentSessionToken())
        fixture.acquisition.result(2L, true)
        idle()
        val replacementToken = fixture.coordinator.controller.currentSessionToken()
        assertNotNull(replacementToken)
        assertEquals(
            activity.getString(R.string.assistant_listening),
            statusText(activity),
        )

        fixture.acquisition.result(1L, false)
        fixture.acquisition.result(1L, true)
        idle()
        assertEquals(replacementToken, fixture.coordinator.controller.currentSessionToken())
        assertEquals(activity.getString(R.string.assistant_listening), statusText(activity))
    }

    @Test
    fun lateOldFailureBeforeNewSuccessIsIgnored() {
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        val activity = controller.get()
        controller.newIntent(activationIntent(AssistantContract.ACTION_VOICE_COMMAND))
        idle()

        fixture.acquisition.result(1L, false)
        idle()
        assertNull(fixture.coordinator.controller.currentSessionToken())
        assertFalse(activity.isFinishing)
        fixture.acquisition.result(2L, true)
        idle()

        assertNotNull(fixture.coordinator.controller.currentSessionToken())
        assertEquals(activity.getString(R.string.assistant_listening), statusText(activity))
    }

    @Test
    fun lateOldSuccessAfterNewFailureCannotRestartOrOverwriteError() {
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        val activity = controller.get()
        controller.newIntent(activationIntent(AssistantContract.ACTION_VOICE_COMMAND))
        idle()

        fixture.acquisition.result(2L, false)
        idle()
        assertEquals(activity.getString(R.string.assistant_bluetooth_error), statusText(activity))
        fixture.acquisition.result(1L, true)
        idle()

        assertNull(fixture.coordinator.controller.currentSessionToken())
        assertEquals(activity.getString(R.string.assistant_bluetooth_error), statusText(activity))
    }

    @Test
    fun nonOwningActivityDestroyDoesNotStopReplacementAndOwningDestroyMayStopIt() {
        grantAssistantRole()
        val firstController = launchController(AssistantContract.ACTION_ASSIST)
        fixture.acquisition.result(1L, true)
        idle()
        val secondController = launchController(AssistantContract.ACTION_ASSIST)
        fixture.acquisition.result(2L, true)
        idle()
        val replacementToken = fixture.coordinator.controller.currentSessionToken()
        assertNotNull(replacementToken)

        firstController.destroy()
        controllers.remove(firstController)
        idle()
        assertEquals(replacementToken, fixture.coordinator.controller.currentSessionToken())
        assertFalse(secondController.get().isFinishing)

        secondController.destroy()
        controllers.remove(secondController)
        idle()
        assertNull(fixture.coordinator.controller.currentSessionToken())
    }

    @Test
    fun activityRendersRealStatesAndFinishesAfterNaturalStandby() {
        val pending = mutableListOf<Runnable>()
        useFixture(CoordinatorFixture(ioExecutor = Executor { pending += it }))
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        val activity = controller.get()
        fixture.acquisition.result(1L, true)
        idle()
        assertEquals(activity.getString(R.string.assistant_listening), statusText(activity))

        fixture.input.commandTranscript("stato")
        idle()
        assertEquals(activity.getString(R.string.assistant_processing), statusText(activity))
        assertEquals(1, pending.size)

        pending.removeAt(0).run()
        idle()
        assertEquals(activity.getString(R.string.assistant_speaking), statusText(activity))
        fixture.output.finishSpeech(SpeechResult.DONE)
        idle()

        assertEquals(activity.getString(R.string.assistant_standby), statusText(activity))
        assertTrue(activity.isFinishing)
        assertNull(fixture.coordinator.controller.currentSessionToken())
    }

    @Test
    fun naturalTerminalAndConvergenceFinishIdempotentlyAfterQueuedDelivery() {
        val callbacks = QueuedCoordinatorExecutor()
        useFixture(CoordinatorFixture(callbackExecutor = callbacks))
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        val activity = controller.get()
        fixture.acquisition.result(1L, true)
        callbacks.runAll()
        fixture.input.commandTranscript("stato")
        callbacks.runAll()
        assertEquals(activity.getString(R.string.assistant_speaking), statusText(activity))

        fixture.output.finishSpeech(SpeechResult.DONE)
        assertFalse(activity.isFinishing)

        // Terminal delivery wins first; convergence delivery must not finish or clean up again.
        callbacks.runNext()
        idle()
        assertTrue(activity.isFinishing)
        val stopsAfterTerminal = fixture.acquisition.stops.toList()
        callbacks.runAll()
        idle()

        assertTrue(activity.isFinishing)
        assertEquals(activity.getString(R.string.assistant_standby), statusText(activity))
        assertEquals(stopsAfterTerminal, fixture.acquisition.stops)
    }

    @Test
    fun engineErrorRemainsVisibleAndDoesNotFinish() {
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        val activity = controller.get()
        fixture.acquisition.result(1L, true)
        idle()
        fixture.input.commandTranscript("stato")
        idle()

        fixture.output.finishSpeech(SpeechResult.ERROR)
        idle()

        assertFalse(activity.isFinishing)
        assertEquals(activity.getString(R.string.assistant_voice_error), statusText(activity))
    }

    @Test
    fun ttsWatchdogExpiryRemainsVisibleAndDoesNotFinish() {
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        val activity = controller.get()
        fixture.acquisition.result(1L, true)
        idle()
        fixture.input.commandTranscript("stato")
        val timeout = fixture.scheduler.entries.last {
            it.delayMillis == VoiceTimeoutPolicy.DEFAULT_TTS_COMPLETION_MILLIS
        }

        fixture.scheduler.fire(timeout)
        idle()

        assertFalse(activity.isFinishing)
        assertEquals(activity.getString(R.string.assistant_voice_error), statusText(activity))
    }

    @Test
    fun newIntentAfterNaturalFinishBeforeDestroyDoesNotStartTurn() {
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        val activity = controller.get()
        fixture.acquisition.result(1L, true)
        idle()
        fixture.input.commandTranscript("stato")
        fixture.output.finishSpeech(SpeechResult.DONE)
        idle()
        assertTrue(activity.isFinishing)
        val startsAfterFinish = fixture.acquisition.starts.size

        controller.newIntent(activationIntent(AssistantContract.ACTION_VOICE_COMMAND))
        idle()

        assertEquals(startsAfterFinish, fixture.acquisition.starts.size)
        controller.destroy()
        controllers.remove(controller)
        idle()
        assertNull(fixture.coordinator.controller.currentSessionToken())
    }

    @Test
    fun acquisitionFailureWithoutTokenRemainsVisibleAndDoesNotFinish() {
        val callbacks = QueuedCoordinatorExecutor()
        useFixture(CoordinatorFixture(callbackExecutor = callbacks))
        grantAssistantRole()
        val activity = launch(AssistantContract.ACTION_ASSIST)

        fixture.acquisition.result(1L, false)
        callbacks.runAll()
        idle()

        assertFalse(activity.isFinishing)
        assertEquals(activity.getString(R.string.assistant_bluetooth_error), statusText(activity))
        assertNull(fixture.coordinator.controller.currentSessionToken())
    }

    @Test
    fun tokenlessCrossHostReplacementStillFinishesOldNaturalAssistant() {
        val callbacks = QueuedCoordinatorExecutor()
        useFixture(CoordinatorFixture(callbackExecutor = callbacks))
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        val activity = controller.get()
        fixture.acquisition.result(1L, true)
        callbacks.runAll()
        driveFixtureToSpeaking(fixture, callbacks)
        fixture.output.finishSpeech(SpeechResult.DONE)

        val replacementHost = fixture.host("replacement")
        val replacement = replacementHost.activate(VoiceActivationSource.HEADSET)!!
        fixture.acquisition.result(replacement.requestId, false)
        val stopsAfterReplacement = fixture.acquisition.stops.toList()

        // QA ordering B: the replacement ends before the old queue is drained.
        callbacks.runAll()
        idle()
        callbacks.runAll()

        assertTrue(activity.isFinishing)
        assertNull(fixture.coordinator.activeActivation)
        assertEquals(stopsAfterReplacement, fixture.acquisition.stops)

        controller.destroy()
        controllers.remove(controller)
        idle()
        assertEquals(stopsAfterReplacement, fixture.acquisition.stops)
        assertNull(fixture.coordinator.controller.currentSessionToken())
    }

    @Test
    fun naturalFinishWhileCrossHostReplacementPendingDoesNotInterruptReplacement() {
        val callbacks = QueuedCoordinatorExecutor()
        val controller = launchNaturalSpeakingAssistant(callbacks)
        val activity = controller.get()
        fixture.output.finishSpeech(SpeechResult.DONE)

        val replacementHost = fixture.host("replacement")
        val replacement = replacementHost.activate(VoiceActivationSource.HEADSET)!!
        assertNull(replacement.sessionToken)
        assertTrue(replacement.isCurrent())

        // QA ordering A: drain the old terminal/convergence callbacks while BVRA is pending.
        callbacks.runAll()
        idle()

        assertTrue(activity.isFinishing)
        assertTrue(replacement.isCurrent())
        assertEquals(replacement, fixture.coordinator.activeActivation)
        assertFalse(fixture.acquisition.stops.contains(replacement.requestId))

        controller.destroy()
        controllers.remove(controller)
        idle()

        assertTrue(replacement.isCurrent())
        assertEquals(replacement, fixture.coordinator.activeActivation)
        assertFalse(fixture.acquisition.stops.contains(replacement.requestId))

        // The old Assistant's finish/detach must not fence or stop the pending replacement.
        fixture.acquisition.result(replacement.requestId, true)
        callbacks.runAll()
        idle()
        val replacementToken = replacement.sessionToken
        assertNotNull(replacementToken)
        assertEquals(replacementToken, fixture.coordinator.controller.currentSessionToken())
        assertTrue(replacement.isCurrent())
    }

    @Test
    fun naturalFinishWhileCrossHostReplacementActiveDoesNotInterruptReplacement() {
        val callbacks = QueuedCoordinatorExecutor()
        val controller = launchNaturalSpeakingAssistant(callbacks)
        val activity = controller.get()
        fixture.output.finishSpeech(SpeechResult.DONE)

        val replacementHost = fixture.host("replacement")
        val replacement = replacementHost.activate()!!
        val replacementToken = replacement.sessionToken
        assertNotNull(replacementToken)
        assertEquals(VoiceState.LISTENING, fixture.coordinator.voiceSnapshot().state)

        // Additional control: an active replacement and non-STANDBY global snapshot cannot block it.
        callbacks.runAll()
        idle()
        callbacks.runAll()
        idle()

        assertTrue(activity.isFinishing)
        assertEquals(replacementToken, fixture.coordinator.controller.currentSessionToken())
        assertTrue(replacement.isCurrent())

        controller.destroy()
        controllers.remove(controller)
        idle()

        assertEquals(replacementToken, fixture.coordinator.controller.currentSessionToken())
        assertTrue(replacement.isCurrent())
        assertEquals(VoiceState.LISTENING, fixture.coordinator.voiceSnapshot().state)
    }

    @Test
    fun oldNaturalEventDoesNotFinishNewSameHostActivation() {
        val callbacks = QueuedCoordinatorExecutor()
        useFixture(CoordinatorFixture(callbackExecutor = callbacks))
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        val activity = controller.get()
        fixture.acquisition.result(1L, true)
        callbacks.runAll()
        driveFixtureToSpeaking(fixture, callbacks)
        fixture.output.finishSpeech(SpeechResult.DONE)

        controller.newIntent(activationIntent(AssistantContract.ACTION_VOICE_COMMAND))
        idle()
        fixture.acquisition.result(2L, false)
        callbacks.runAll()
        idle()

        assertFalse(activity.isFinishing)
        assertEquals(activity.getString(R.string.assistant_bluetooth_error), statusText(activity))
    }

    @Test
    fun crossHostReplacementDoesNotFinishOldNonNaturalAssistant() {
        val callbacks = QueuedCoordinatorExecutor()
        useFixture(CoordinatorFixture(callbackExecutor = callbacks))
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        val activity = controller.get()
        fixture.acquisition.result(1L, true)
        callbacks.runAll()

        val replacementHost = fixture.host("replacement")
        val replacement = replacementHost.activate(VoiceActivationSource.HEADSET)!!
        fixture.acquisition.result(replacement.requestId, false)
        callbacks.runAll()
        idle()

        assertFalse(activity.isFinishing)
        assertNull(fixture.coordinator.activeActivation)
    }

    @Test
    fun explicitStopWhilePendingShowsStandbyAndLateResultsCannotOverwrite() {
        val callbacks = QueuedCoordinatorExecutor()
        useFixture(CoordinatorFixture(callbackExecutor = callbacks))
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        val activity = controller.get()
        val host = ReflectionHelpers.getField(activity, "voiceHost") as VoiceHostRegistration
        val pending = host.currentActivation!!
        assertNull(pending.sessionToken)

        assertTrue(activity.findViewById<Button>(R.id.assistant_stop_speaking_button).performClick())
        callbacks.runAll()
        idle()

        assertEquals(activity.getString(R.string.assistant_standby), statusText(activity))
        assertEquals(listOf(pending.requestId), fixture.acquisition.stops)

        fixture.acquisition.result(pending.requestId, true)
        fixture.acquisition.result(pending.requestId, false)
        callbacks.runAll()
        idle()

        assertEquals(activity.getString(R.string.assistant_standby), statusText(activity))
        assertNull(fixture.coordinator.controller.currentSessionToken())
        assertNull(fixture.coordinator.activeActivation)
        controller.destroy()
        controllers.remove(controller)
        idle()
    }

    @Test
    fun explicitStopWithTokenRemainsOrdinaryStandbyNotReplacedInactive() {
        val callbacks = QueuedCoordinatorExecutor()
        useFixture(CoordinatorFixture(callbackExecutor = callbacks))
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        val activity = controller.get()
        val host = ReflectionHelpers.getField(activity, "voiceHost") as VoiceHostRegistration
        val activation = host.currentActivation!!
        fixture.acquisition.result(activation.requestId, true)
        callbacks.runAll()
        idle()
        assertNotNull(activation.sessionToken)

        assertTrue(activity.findViewById<Button>(R.id.assistant_stop_speaking_button).performClick())
        callbacks.runAll()
        idle()

        assertEquals(activity.getString(R.string.assistant_standby), statusText(activity))
        assertTrue(statusText(activity) != activity.getString(R.string.assistant_inactive))
        assertNull(fixture.coordinator.activeActivation)
        controller.destroy()
        controllers.remove(controller)
        idle()
    }

    @Test
    fun replacedPendingAssistantRendersInactiveWithLateResultBeforeOrAfterCompletion() {
        listOf(true, false).forEach { lateResultBeforeCompletion ->
            val callbacks = QueuedCoordinatorExecutor()
            useFixture(CoordinatorFixture(callbackExecutor = callbacks))
            grantAssistantRole()
            val controller = launchController(AssistantContract.ACTION_ASSIST)
            val activity = controller.get()
            val oldHost = ReflectionHelpers.getField(activity, "voiceHost") as VoiceHostRegistration
            val old = oldHost.currentActivation!!
            assertNull(old.sessionToken)
            val replacementHost = fixture.host("replacement-pending-$lateResultBeforeCompletion")
            replacementHost.activate(VoiceActivationSource.PHONE)!!

            if (lateResultBeforeCompletion) {
                fixture.acquisition.result(old.requestId, true)
            }
            driveFixtureToSpeaking(fixture, callbacks)
            fixture.output.finishSpeech(SpeechResult.DONE)
            if (!lateResultBeforeCompletion) {
                fixture.acquisition.result(old.requestId, true)
            }
            callbacks.runAll()
            idle()

            assertEquals(activity.getString(R.string.assistant_inactive), statusText(activity))
            assertFalse(activity.isFinishing)
            assertNull(fixture.coordinator.activeActivation)
            controller.destroy()
            controllers.remove(controller)
            idle()
        }
    }

    @Test
    fun replacedListeningAndSpeakingAssistantNeverReturnsToZombieSessionText() {
        listOf(VoiceState.LISTENING, VoiceState.SPEAKING).forEach { oldState ->
            val callbacks = QueuedCoordinatorExecutor()
            useFixture(CoordinatorFixture(callbackExecutor = callbacks))
            grantAssistantRole()
            val controller = launchController(AssistantContract.ACTION_ASSIST)
            val activity = controller.get()
            val oldHost = ReflectionHelpers.getField(activity, "voiceHost") as VoiceHostRegistration
            val old = oldHost.currentActivation!!
            fixture.acquisition.result(old.requestId, true)
            callbacks.runAll()
            if (oldState == VoiceState.SPEAKING) {
                driveFixtureToSpeaking(fixture, callbacks)
            }
            idle()
            assertNotNull(old.sessionToken)

            val replacementHost = fixture.host("replacement-$oldState")
            replacementHost.activate(VoiceActivationSource.PHONE)!!
            fixture.acquisition.result(old.requestId, false)
            callbacks.runAll()
            idle()
            assertEquals(activity.getString(R.string.assistant_inactive), statusText(activity))

            driveFixtureToSpeaking(fixture, callbacks)
            fixture.output.finishSpeech(SpeechResult.DONE)
            fixture.acquisition.result(old.requestId, true)
            callbacks.runAll()
            idle()

            assertEquals(activity.getString(R.string.assistant_inactive), statusText(activity))
            assertFalse(activity.isFinishing)
            assertNull(fixture.coordinator.activeActivation)
            controller.destroy()
            controllers.remove(controller)
            idle()
        }
    }

    @Test
    fun synchronousErrorAndTimeoutRemainVisibleAndDoNotFinish() {
        val cases = listOf(
            SpeechResult.ERROR to VoiceTerminalCause.ERROR,
            null to VoiceTerminalCause.TIMEOUT,
        )
        cases.forEach { (speechResult, expectedCause) ->
            listOf(VoiceActivationSource.HEADSET, VoiceActivationSource.PHONE).forEach { source ->
                val configured = if (speechResult != null) {
                    CoordinatorFixture(
                        synchronousCompletion = true,
                        synchronousResult = speechResult,
                    )
                } else {
                    CoordinatorFixture(
                        synchronousCompletion = true,
                        schedulerOverride = ImmediateTimeoutScheduler(30_000L),
                        output = FakeCoordinatorSpeechOutput(),
                    )
                }
                useFixture(configured)
                grantAssistantRole()
                val controller = launchController(AssistantContract.ACTION_ASSIST)
                val activity = controller.get()
                val host = ReflectionHelpers.getField(activity, "voiceHost") as VoiceHostRegistration

                if (source == VoiceActivationSource.HEADSET) {
                    fixture.acquisition.result(host.currentActivation!!.requestId, true)
                } else {
                    assertTrue(
                        activity.findViewById<Button>(R.id.assistant_phone_microphone_button)
                            .performClick(),
                    )
                }
                idle()

                val activation = host.currentActivation!!
                assertEquals(source, activation.source)
                assertEquals(expectedCause, activation.terminalCause)
                assertEquals(expectedCause, fixture.coordinator.voiceSnapshot().terminalCause)
                assertEquals(activity.getString(R.string.assistant_voice_error), statusText(activity))
                assertFalse(activity.isFinishing)

                controller.destroy()
                controllers.remove(controller)
                idle()
            }
        }
    }

    private fun launchNaturalSpeakingAssistant(
        callbacks: QueuedCoordinatorExecutor,
    ): ActivityController<AssistantActivity> {
        useFixture(CoordinatorFixture(callbackExecutor = callbacks))
        grantAssistantRole()
        val controller = launchController(AssistantContract.ACTION_ASSIST)
        fixture.acquisition.result(1L, true)
        callbacks.runAll()
        idle()
        driveFixtureToSpeaking(fixture, callbacks)
        idle()
        return controller
    }

    private fun useFixture(newFixture: CoordinatorFixture) {
        fixture.close()
        fixture = newFixture
        app.container = AppContainer(app, fixture.coordinator)
    }

    private fun launch(action: String): AssistantActivity {
        val controller = launchController(action)
        idle()
        return controller.get()
    }

    private fun launchController(action: String): ActivityController<AssistantActivity> {
        val controller = Robolectric.buildActivity(
            AssistantActivity::class.java,
            activationIntent(action),
        )
        controllers += controller
        controller.setup()
        idle()
        return controller
    }

    private fun activationIntent(action: String): Intent =
        Intent(app, AssistantActivity::class.java).setAction(action)

    private fun statusText(activity: AssistantActivity): String =
        activity.findViewById<TextView>(R.id.assistant_status_text).text.toString()

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun grantAssistantRole() {
        val roleManager = app.getSystemService(RoleManager::class.java)
        shadowOf(roleManager).addAvailableRole(RoleManager.ROLE_ASSISTANT)
        shadowOf(roleManager).addHeldRole(RoleManager.ROLE_ASSISTANT)
    }

    private fun denyAssistantRole() {
        ShadowRoleManager.reset()
    }
}
