package it.x8k.voya.platform

import android.os.Looper
import it.x8k.voya.core.VoiceSessionAudioRouter
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ToneAlertPlayerTest {
    private val looper = shadowOf(Looper.getMainLooper())

    @Test
    fun releaseFailureIsContainedAndNextAlertRetries() {
        val router = FakeAudioRouter()
        router.releaseFailuresBeforeSuccess = 1
        val player = ToneAlertPlayer(router)

        player.playNotificationAlert()
        looper.idleFor(Duration.ofSeconds(1))
        assertEquals(1, router.releaseCalls)

        player.playNotificationAlert()
        looper.idleFor(Duration.ofSeconds(1))
        assertEquals(2, router.releaseCalls)
        assertEquals(2, router.acquireCalls)
    }

    @Test
    fun realRouterRecoversDirtyRouteBeforeNextTone() {
        val controller = RecordingRouteController()
        controller.clearFailuresBeforeSuccess = 1
        val player = ToneAlertPlayer(BluetoothAudioRouter(controller))

        player.playNotificationAlert()
        looper.idleFor(Duration.ofSeconds(1))
        assertEquals(1, controller.routeCalls)

        player.playNotificationAlert()
        looper.runOneTask()

        assertEquals(2, controller.routeCalls)
        looper.idleFor(Duration.ofSeconds(1))
        assertEquals(2, controller.routeCalls)
    }

    private class RecordingRouteController : BluetoothAudioRouteController {
        var routeCalls = 0
        var clearFailuresBeforeSuccess = 0

        override fun routeAudio() {
            routeCalls += 1
        }

        override fun clearCommunicationDevice() {
            if (clearFailuresBeforeSuccess > 0) {
                clearFailuresBeforeSuccess -= 1
                throw IllegalStateException("clear failed")
            }
        }

        override fun clearLegacyAudio() = clearCommunicationDevice()

        override fun setModeNormal() = Unit
    }

    private class FakeAudioRouter : VoiceSessionAudioRouter {
        var acquireCalls = 0
        var releaseCalls = 0
        var releaseFailuresBeforeSuccess = 0

        override fun acquire(owner: String) {
            acquireCalls += 1
        }

        override fun release(owner: String) {
            releaseCalls += 1
            if (releaseFailuresBeforeSuccess > 0) {
                releaseFailuresBeforeSuccess -= 1
                throw IllegalStateException("release failed")
            }
        }
    }
}
