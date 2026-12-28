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

@SuppressLint("MissingPermission")
class HeadsetVoiceSession(
    context: Context,
    private val audioRouter: BluetoothAudioRouter,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bluetoothAdapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
    private val owner = "headset-${System.identityHashCode(this)}"
    private var headset: BluetoothHeadset? = null
    private var activeDevice: BluetoothDevice? = null
    private var startRequested = false
    private var startCallback: ((Boolean) -> Unit)? = null
    private var routeHeld = false

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            mainHandler.post {
                if (profile != BluetoothProfile.HEADSET) {
                    return@post
                }
                headset = proxy as BluetoothHeadset
                startOnConnectedDevice()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            mainHandler.post {
                if (profile != BluetoothProfile.HEADSET) {
                    return@post
                }
                headset = null
                activeDevice = null
                releaseAudioRoute()
                finishStart(false)
            }
        }
    }

    fun start(onResult: (Boolean) -> Unit) {
        mainHandler.post {
            if (!hasBluetoothPermission()) {
                onResult(false)
                return@post
            }
            startCallback = onResult
            startRequested = true
            val current = headset
            if (current != null) {
                startOnConnectedDevice()
                return@post
            }
            val adapter = bluetoothAdapter
            if (adapter == null || !adapter.getProfileProxy(appContext, profileListener, BluetoothProfile.HEADSET)) {
                finishStart(false)
            }
        }
    }

    fun stop() {
        mainHandler.post {
            startRequested = false
            startCallback = null
            activeDevice?.let { device ->
                try {
                    headset?.stopVoiceRecognition(device)
                } catch (_: Exception) {
                    // The profile may already be disconnected.
                }
            }
            activeDevice = null
            releaseAudioRoute()
        }
    }

    fun close() {
        stop()
        mainHandler.post {
            val current = headset
            if (current != null) {
                bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HEADSET, current)
                headset = null
            }
        }
    }

    private fun startOnConnectedDevice() {
        if (!startRequested) {
            return
        }
        val current = headset ?: return
        val device = current.connectedDevices.firstOrNull()
        if (device == null) {
            finishStart(false)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !current.isVoiceRecognitionSupported(device)
        ) {
            finishStart(false)
            return
        }
        activeDevice = device
        audioRouter.acquire(owner)
        routeHeld = true
        val started = try {
            current.startVoiceRecognition(device)
        } catch (_: Exception) {
            false
        }
        finishStart(started)
    }

    private fun finishStart(result: Boolean) {
        if (!startRequested) {
            return
        }
        startRequested = false
        if (!result) {
            activeDevice = null
            releaseAudioRoute()
        }
        val callback = startCallback
        startCallback = null
        callback?.invoke(result)
    }

    private fun releaseAudioRoute() {
        if (routeHeld) {
            audioRouter.release(owner)
            routeHeld = false
        }
    }

    private fun hasBluetoothPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
}
