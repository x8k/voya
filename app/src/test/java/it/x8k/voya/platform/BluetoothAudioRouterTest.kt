package it.x8k.voya.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BluetoothAudioRouterTest {
    private lateinit var controller: FakeRouteController
    private lateinit var router: BluetoothAudioRouter

    @Before
    fun setUp() {
        controller = FakeRouteController()
        router = BluetoothAudioRouter(controller)
    }

    @Test
    fun clearFailureRetainsOwnershipAndRetryActuallyClears() {
        controller.clearFailuresBeforeSuccess = 1
        router.acquire("owner")

        assertThrows(IllegalStateException::class.java) { router.release("owner") }
        assertEquals(listOf("clear", "mode"), controller.events)

        router.release("owner")
        assertEquals(listOf("clear", "mode", "clear", "mode"), controller.events)

        router.release("owner")
        assertEquals(4, controller.events.size)
    }

    @Test
    fun modeFailureRetainsOwnershipAndRetryRestoresMode() {
        controller.modeFailuresBeforeSuccess = 1
        router.acquire("owner")

        assertThrows(IllegalStateException::class.java) { router.release("owner") }
        assertEquals(listOf("clear", "mode"), controller.events)

        router.release("owner")
        assertEquals(listOf("clear", "mode", "clear", "mode"), controller.events)

        router.release("owner")
        assertEquals(4, controller.events.size)
    }

    @Test
    fun closeRetriesOwnerRetainedAfterFailedRelease() {
        controller.clearFailuresBeforeSuccess = Int.MAX_VALUE
        router.acquire("owner")
        assertThrows(IllegalStateException::class.java) { router.release("owner") }
        assertEquals(listOf("clear", "mode"), controller.events)

        controller.clearFailuresBeforeSuccess = 0
        router.close()
        assertEquals(listOf("clear", "mode", "clear", "mode"), controller.events)

        router.close()
        assertEquals(4, controller.events.size)
    }

    @Test
    fun nonFinalOwnerReleaseDoesNotClearSharedRoute() {
        router.acquire("first")
        router.acquire("second")

        router.release("first")
        assertEquals(emptyList<String>(), controller.events)

        router.release("second")
        assertEquals(listOf("clear", "mode"), controller.events)
    }

    @Test
    fun sameOwnerAcquireRecoversPartialFailureBeforeReuse() {
        listOf("clear", "mode").forEach { failure ->
            val controller = FakeRouteController()
            val router = BluetoothAudioRouter(controller)
            if (failure == "clear") {
                controller.clearFailuresBeforeSuccess = 1
            } else {
                controller.modeFailuresBeforeSuccess = 1
            }
            router.acquire("owner")
            assertThrows(IllegalStateException::class.java) { router.release("owner") }
            assertEquals(1, controller.routeCalls)

            router.acquire("owner")

            assertEquals(2, controller.routeCalls)
            router.release("owner")
        }
    }

    @Test
    fun newOwnerRecoversRouteBeforeRetainedOwnerRetry() {
        listOf("clear", "mode").forEach { failure ->
            val controller = FakeRouteController()
            val router = BluetoothAudioRouter(controller)
            if (failure == "clear") {
                controller.clearFailuresBeforeSuccess = 1
            } else {
                controller.modeFailuresBeforeSuccess = 1
            }
            router.acquire("A")
            assertThrows(IllegalStateException::class.java) { router.release("A") }

            router.acquire("B")
            assertEquals(2, controller.routeCalls)
            val eventsAfterRecovery = controller.events.toList()

            router.release("A")
            assertEquals(eventsAfterRecovery, controller.events)

            router.release("B")
            assertEquals(eventsAfterRecovery + listOf("clear", "mode"), controller.events)
        }
    }

    @Test
    fun newOwnerIsNotAddedWhenRouteRecoveryFails() {
        controller.clearFailuresBeforeSuccess = 1
        router.acquire("A")
        assertThrows(IllegalStateException::class.java) { router.release("A") }
        controller.routeFailuresBeforeSuccess = 1

        assertThrows(IllegalStateException::class.java) { router.acquire("B") }
        assertEquals(2, controller.routeCalls)
        val eventsAfterFailedRecovery = controller.events.toList()
        router.release("B")
        assertEquals(eventsAfterFailedRecovery, controller.events)

        router.release("A")
        router.acquire("B")
        assertEquals(3, controller.routeCalls)
        router.release("B")
    }

    private class FakeRouteController : BluetoothAudioRouteController {
        val events = mutableListOf<String>()
        var routeCalls = 0
        var routeFailuresBeforeSuccess = 0
        var clearFailuresBeforeSuccess = 0
        var modeFailuresBeforeSuccess = 0

        override fun routeAudio() {
            routeCalls += 1
            if (routeFailuresBeforeSuccess > 0) {
                routeFailuresBeforeSuccess -= 1
                throw IllegalStateException("route failed")
            }
        }

        override fun clearCommunicationDevice() {
            events += "clear"
            if (clearFailuresBeforeSuccess > 0) {
                clearFailuresBeforeSuccess -= 1
                throw IllegalStateException("clear failed")
            }
        }

        override fun clearLegacyAudio() {
            clearCommunicationDevice()
        }

        override fun setModeNormal() {
            events += "mode"
            if (modeFailuresBeforeSuccess > 0) {
                modeFailuresBeforeSuccess -= 1
                throw IllegalStateException("mode failed")
            }
        }
    }
}
