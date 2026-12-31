package it.x8k.voya.platform

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.os.Looper
import it.x8k.voya.core.VoiceSessionAudioRouter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowBluetoothDevice
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class HeadsetVoiceSessionTest {
    private lateinit var context: Application
    private lateinit var profile: BluetoothHeadset
    private lateinit var device: BluetoothDevice
    private lateinit var router: FakeAudioRouter
    private lateinit var session: HeadsetVoiceSession
    private lateinit var looper: org.robolectric.shadows.ShadowLooper
    private val startCalls = mutableListOf<BluetoothDevice>()
    private val stopCalls = mutableListOf<BluetoothDevice>()
    private var startHandler: (BluetoothHeadset, BluetoothDevice) -> Boolean = { _, _ -> true }
    private var stopHandler: (BluetoothHeadset, BluetoothDevice) -> Boolean = { _, _ -> true }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication() as Application
        shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        looper = shadowOf(Looper.getMainLooper())
        val adapter = checkNotNull(
            context.getSystemService(BluetoothManager::class.java)?.adapter,
        )
        device = ShadowBluetoothDevice.newInstance("00:11:22:33:44:55")
        profile = ReflectionHelpers.callConstructor(BluetoothHeadset::class.java)
        shadowOf(profile).addConnectedDevice(device)
        shadowOf(profile).setVoiceRecognitionSupported(true)
        shadowOf(adapter).setProfileProxy(BluetoothProfile.HEADSET, profile)
        router = FakeAudioRouter()
        session = HeadsetVoiceSession(
            context,
            router,
            { profile, device ->
                startCalls += device
                startHandler(profile, device)
            },
            { profile, device ->
                stopCalls += device
                stopHandler(profile, device)
            },
        )
    }

    @After
    fun tearDown() {
        startHandler = { _, _ -> true }
        stopHandler = { _, _ -> true }
        session.close()
        looper.idle()
        ShadowBluetoothDevice.reset()
    }

    @Test
    fun falseStopAndRouteReleaseAreRetriedWithoutBlindLaterStop() {
        stopHandler = { _, _ -> stopCalls.size >= 2 }
        router.releaseFailuresBeforeSuccess = 1
        assertTrue(startSession(1L))

        session.stop(1L)
        looper.idle()

        assertEquals(2, stopCalls.size)
        assertEquals(2, router.released.size)
        session.stop(1L)
        looper.idle()
        assertEquals(2, stopCalls.size)
    }

    @Test
    fun exceptionalStopRetainsOwnershipForCloseAndStillReleasesRoute() {
        stopHandler = { _, _ -> throw IllegalStateException("stop failed") }
        assertTrue(startSession(1L))

        session.stop(1L)
        looper.idle()

        assertEquals(2, stopCalls.size)
        assertEquals(1, router.released.size)
        stopHandler = { _, _ -> true }
        session.close()
        looper.idle()
        assertEquals(3, stopCalls.size)
    }

    @Test
    fun distinctDeviceReplacementDoesNotOrphanFailedStopOrStopReplacement() {
        val replacementDevice = ShadowBluetoothDevice.newInstance("00:11:22:33:44:66")
        val successfulStops = mutableListOf<BluetoothDevice>()
        var failStops = true
        stopHandler = { _, stoppedDevice ->
            if (failStops) {
                false
            } else {
                successfulStops += stoppedDevice
                true
            }
        }
        assertTrue(startSession(1L))
        shadowOf(profile).removeDevice(device)
        shadowOf(profile).addConnectedDevice(replacementDevice)
        var replacementResult: Boolean? = null

        session.stop(1L)
        session.start(2L) { replacementResult = it }
        looper.idle()

        assertEquals(true, replacementResult)
        assertEquals(2, router.acquired.size)
        assertTrue(stopCalls.isNotEmpty())
        assertTrue(stopCalls.all { it == device })

        // A late stop for retained A must not resolve to or cancel replacement B.
        session.stop(1L)
        looper.idle()
        assertTrue(stopCalls.all { it == device })

        failStops = false
        session.close()
        looper.idle()

        assertTrue(successfulStops.contains(device))
        assertTrue(successfulStops.contains(replacementDevice))
        assertEquals(router.acquired.toSet(), router.released.toSet())
    }

    @Test
    fun sameDeviceReplacementFailsClosedAndCloseRetriesRetainedOwner() {
        var failStops = true
        stopHandler = { _, _ -> !failStops }
        assertTrue(startSession(1L))
        var replacementResult: Boolean? = null

        session.stop(1L)
        session.start(2L) { replacementResult = it }
        looper.idle()

        assertEquals(false, replacementResult)
        assertEquals(1, router.acquired.size)
        val callsBeforeClose = stopCalls.size
        failStops = false
        session.close()
        looper.idle()

        assertTrue(stopCalls.size > callsBeforeClose)
        assertEquals(router.acquired.toSet(), router.released.toSet())
    }

    @Test
    fun reusedRequestIdIsRejectedWithoutTouchingCurrentOrRetainedWork() {
        assertTrue(startSession(1L))
        var reusedResult: Boolean? = null

        session.start(1L) { reusedResult = it }
        looper.idle()

        assertEquals(false, reusedResult)
        assertEquals(1, startCalls.size)
        assertTrue(stopCalls.isEmpty())

        session.stop(1L)
        looper.idle()
        session.start(1L) { reusedResult = it }
        looper.idle()

        assertEquals(false, reusedResult)
        assertEquals(1, startCalls.size)
    }

    @Test
    fun routeFailureAfterSuccessfulHardwareStopRemainsRetryableByClose() {
        router.releaseFailuresBeforeSuccess = Int.MAX_VALUE
        assertTrue(startSession(1L))

        session.stop(1L)
        looper.idle()

        assertEquals(1, stopCalls.size)
        assertEquals(2, router.released.size)
        router.releaseFailuresBeforeSuccess = 0
        session.close()
        looper.idle()
        assertEquals(3, router.released.size)

        session.close()
        looper.idle()
        assertEquals(3, router.released.size)
    }

    private fun startSession(requestId: Long): Boolean {
        var result: Boolean? = null
        session.start(requestId) { result = it }
        looper.idle()
        return checkNotNull(result)
    }

    private class FakeAudioRouter : VoiceSessionAudioRouter {
        val acquired = mutableListOf<String>()
        val released = mutableListOf<String>()
        var releaseFailuresBeforeSuccess = 0

        override fun acquire(owner: String) {
            acquired += owner
        }

        override fun release(owner: String) {
            released += owner
            if (releaseFailuresBeforeSuccess > 0) {
                releaseFailuresBeforeSuccess -= 1
                throw IllegalStateException("release failed")
            }
        }
    }
}
