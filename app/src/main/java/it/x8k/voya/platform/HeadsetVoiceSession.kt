package it.x8k.voya.platform

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import it.x8k.voya.core.VoiceSessionAcquisition
import it.x8k.voya.core.VoiceSessionAudioRouter
import java.util.concurrent.atomic.AtomicLong

internal fun interface VoiceRecognitionStart {
    fun start(profile: BluetoothHeadset, device: BluetoothDevice): Boolean
}

internal fun interface VoiceRecognitionStop {
    fun stop(profile: BluetoothHeadset, device: BluetoothDevice): Boolean
}

@SuppressLint("MissingPermission")
class HeadsetVoiceSession internal constructor(
    context: Context,
    private val audioRouter: VoiceSessionAudioRouter,
    private val startRecognition: VoiceRecognitionStart,
    private val stopRecognition: VoiceRecognitionStop,
) : VoiceSessionAcquisition {
    internal constructor(
        context: Context,
        audioRouter: VoiceSessionAudioRouter,
        stopRecognition: VoiceRecognitionStop,
    ) : this(
        context,
        audioRouter,
        VoiceRecognitionStart { profile, device -> profile.startVoiceRecognition(device) },
        stopRecognition,
    )

    constructor(
        context: Context,
        audioRouter: VoiceSessionAudioRouter,
    ) : this(
        context,
        audioRouter,
        VoiceRecognitionStart { profile, device -> profile.startVoiceRecognition(device) },
        VoiceRecognitionStop { profile, device -> profile.stopVoiceRecognition(device) },
    )

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bluetoothAdapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
    private val owner = "headset-${System.identityHashCode(this)}"
    private val legacyRequestIds = AtomicLong(-1L)
    private val routeSequence = AtomicLong(0L)
    private val usedRequestIds = mutableSetOf<Long>()
    private val requests = mutableMapOf<Long, Request>()
    private var currentRequest: Request? = null
    private val hardwareOwners = mutableMapOf<HardwareKey, Request>()
    private val pendingRoutes = mutableMapOf<String, Request>()
    private var headset: BluetoothHeadset? = null
    private var closed = false

    private data class HardwareKey(
        val profile: BluetoothHeadset,
        val device: BluetoothDevice,
    )

    private class Request(
        val id: Long,
        var callback: ((Boolean) -> Unit)?,
    ) {
        var startRequested = true
        var finished = false
        var activeDevice: BluetoothDevice? = null
        var profile: BluetoothHeadset? = null
        var routeOwner: String? = null
        var routeHeld = false
        var hardwareStopAttempts = 0
        var hardwareRetryPending = false
        var routeReleaseAttempts = 0
        var routeRetryPending = false
    }

    /** Legacy entry point retained for callers outside the coordinator. */
    fun start(onResult: (Boolean) -> Unit) {
        start(legacyRequestIds.getAndDecrement(), onResult)
    }

    /**
     * Starts one explicitly identified BVRA request. IDs are single-use for this session's lifetime:
     * reuse fails without touching the current request, so a late stop cannot resolve to a replacement.
     */
    override fun start(requestId: Long, onResult: (Boolean) -> Unit) {
        mainHandler.post {
            startOnMain(requestId, onResult)
        }
    }

    /** Legacy stop retained for callers outside the coordinator. */
    fun stop() {
        mainHandler.post {
            val current = currentRequest
            if (current != null) {
                cancelRequest(current)
            } else {
                hardwareOwners.values.toList().forEach(::cancelRequest)
            }
        }
    }

    /** Stops only the supplied request, never whichever request happens to be newest. */
    override fun stop(requestId: Long) {
        mainHandler.post {
            val request = requests[requestId]
                ?: hardwareOwners.values.firstOrNull { it.id == requestId }
                ?: pendingRoutes.values.firstOrNull { it.id == requestId }
            request?.let(::cancelRequest)
        }
    }

    fun close() {
        mainHandler.post {
            // Close is also the manual retry boundary for retained hardware and route owners.
            closed = true
            val retained = requests.values + hardwareOwners.values + pendingRoutes.values
            retained.distinct().forEach(::cancelRequest)
            currentRequest = null
            closeProfileIfUnused()
        }
    }

    private fun startOnMain(requestId: Long, onResult: (Boolean) -> Unit) {
        if (closed) {
            onResult(false)
            return
        }
        if (!usedRequestIds.add(requestId)) {
            onResult(false)
            return
        }
        currentRequest?.let(::cancelRequest)
        val request = Request(requestId, onResult)
        requests[requestId] = request
        currentRequest = request
        if (!hasBluetoothPermission()) {
            finishStart(request, false)
            return
        }
        val current = headset
        if (current != null) {
            startOnConnectedDevice(request, current)
            return
        }
        val adapter = bluetoothAdapter
        if (adapter == null) {
            finishStart(request, false)
            return
        }
        val profileListener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                mainHandler.post {
                    if (profile != BluetoothProfile.HEADSET) {
                        return@post
                    }
                    val connected = proxy as? BluetoothHeadset
                    if (!canStart(request)) {
                        if (connected != null && connected !== headset) {
                            closeProxy(connected)
                        }
                        return@post
                    }
                    if (connected == null) {
                        finishStart(request, false)
                        return@post
                    }
                    headset = connected
                    startOnConnectedDevice(request, connected)
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                mainHandler.post {
                    if (profile != BluetoothProfile.HEADSET || !isCurrent(request)) {
                        return@post
                    }
                    headset = null
                    if (request.startRequested && !request.finished) {
                        finishStart(request, false)
                    } else {
                        cancelRequest(request)
                    }
                }
            }
        }
        val requested = try {
            adapter.getProfileProxy(appContext, profileListener, BluetoothProfile.HEADSET)
        } catch (_: Exception) {
            false
        }
        if (!requested) {
            finishStart(request, false)
        }
    }

    private fun startOnConnectedDevice(request: Request, profile: BluetoothHeadset) {
        if (!canStart(request)) {
            return
        }
        val device = try {
            profile.connectedDevices.firstOrNull()
        } catch (_: Exception) {
            null
        }
        if (device == null) {
            finishStart(request, false)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !try {
                profile.isVoiceRecognitionSupported(device)
            } catch (_: Exception) {
                false
            }
        ) {
            finishStart(request, false)
            return
        }
        val key = HardwareKey(profile, device)
        val previous = hardwareOwners[key]
        if (previous != null && previous !== request) {
            // A same-device replacement may claim the key only after the old owner is stopped.
            // A distinct device never blocks or cleans the new request's independent ownership.
            stopHardware(previous)
            if (hardwareOwners[key] === previous) {
                finishStart(request, false)
                return
            }
        }
        request.activeDevice = device
        request.profile = profile
        // Claim the exact profile/device before any external call. Stale cleanup revalidates this
        // key and can never issue a blind stop against a replacement which owns the same device.
        hardwareOwners[key] = request
        val routeOwner = "$owner-${request.id}-${routeSequence.incrementAndGet()}"
        request.routeOwner = routeOwner
        val started = try {
            audioRouter.acquire(routeOwner)
            request.routeHeld = true
            startRecognition.start(profile, device)
        } catch (_: Exception) {
            false
        }
        finishStart(request, started)
    }

    private fun finishStart(request: Request, result: Boolean) {
        if (request.finished) {
            return
        }
        if (!isCurrent(request)) {
            // A stale successful start may still have acquired hardware. Clean only its own
            // device/route and suppress its callback; the replacement is untouched.
            request.finished = true
            request.callback = null
            cleanHardware(request)
            requests.remove(request.id)
            return
        }
        request.startRequested = false
        request.finished = true
        if (!result) {
            cleanHardware(request)
            requests.remove(request.id)
            if (currentRequest === request) {
                currentRequest = null
            }
        }
        val callback = request.callback
        request.callback = null
        callback?.invoke(result)
    }

    private fun cancelRequest(request: Request) {
        if (requests[request.id] === request) {
            requests.remove(request.id)
        }
        if (currentRequest === request) {
            currentRequest = null
        }
        request.startRequested = false
        request.finished = true
        request.callback = null
        cleanHardware(request)
    }

    private fun cleanHardware(request: Request) {
        stopHardware(request)
        releaseRoute(request)
    }

    private fun stopHardware(request: Request) {
        val device = request.activeDevice
        val profile = request.profile
        if (device == null || profile == null) {
            request.activeDevice = null
            request.profile = null
            return
        }
        val key = HardwareKey(profile, device)
        if (hardwareOwners[key] !== request) {
            // A replacement owns this exact device/profile now. Never issue a blind stale stop.
            request.activeDevice = null
            request.profile = null
            return
        }
        request.hardwareStopAttempts += 1
        val stopped = try {
            stopRecognition.stop(profile, device)
        } catch (_: Exception) {
            false
        }
        if (stopped) {
            if (hardwareOwners[key] === request) {
                hardwareOwners.remove(key)
            }
            request.activeDevice = null
            request.profile = null
        } else if (request.hardwareStopAttempts < MAX_CLEANUP_ATTEMPTS &&
            !request.hardwareRetryPending
        ) {
            // The per-device map retains failed owners even after requests/currentRequest change.
            request.hardwareRetryPending = true
            mainHandler.post {
                request.hardwareRetryPending = false
                if (hardwareOwners[key] === request) {
                    stopHardware(request)
                }
            }
        }
    }

    private fun releaseRoute(request: Request) {
        val routeOwner = request.routeOwner
        if (!request.routeHeld || routeOwner == null) {
            request.routeOwner = null
            request.routeHeld = false
            return
        }
        // Route retention is independent of hardware ownership and of the active request map.
        pendingRoutes[routeOwner] = request
        request.routeReleaseAttempts += 1
        val released = try {
            audioRouter.release(routeOwner)
            true
        } catch (_: Exception) {
            false
        }
        if (released) {
            pendingRoutes.remove(routeOwner)
            request.routeOwner = null
            request.routeHeld = false
        } else if (request.routeReleaseAttempts < MAX_CLEANUP_ATTEMPTS &&
            !request.routeRetryPending
        ) {
            // A per-session sequence makes every route owner unique, even if a caller reuses an id.
            request.routeRetryPending = true
            mainHandler.post {
                request.routeRetryPending = false
                releaseRoute(request)
            }
        }
    }

    private fun closeProfileIfUnused() {
        if (hardwareOwners.isNotEmpty()) {
            return
        }
        val current = headset
        headset = null
        if (current != null) {
            closeProxy(current)
        }
    }

    private fun closeProxy(proxy: BluetoothHeadset) {
        try {
            bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HEADSET, proxy)
        } catch (_: Exception) {
            // A stale proxy may already have been disconnected by Android.
        }
    }

    private fun canStart(request: Request): Boolean =
        isCurrent(request) && request.startRequested && !request.finished

    private fun isCurrent(request: Request): Boolean =
        !closed && currentRequest === request && requests[request.id] === request

    private fun hasBluetoothPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    private companion object {
        const val MAX_CLEANUP_ATTEMPTS = 2
    }
}
