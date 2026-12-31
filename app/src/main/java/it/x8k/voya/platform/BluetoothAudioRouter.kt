package it.x8k.voya.platform

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import it.x8k.voya.core.VoiceSessionAudioRouter

internal interface BluetoothAudioRouteController {
    fun routeAudio()
    fun clearCommunicationDevice()
    fun clearLegacyAudio()
    fun setModeNormal()
}

@SuppressLint("MissingPermission")
private class AndroidBluetoothAudioRouteController(
    private val audioManager: AudioManager,
) : BluetoothAudioRouteController {
    override fun routeAudio() {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val device = audioManager.availableCommunicationDevices
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                ?: audioManager.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
            if (device != null) {
                audioManager.setCommunicationDevice(device)
            }
        } else {
            routeLegacyAudio()
        }
    }

    @TargetApi(Build.VERSION_CODES.S)
    override fun clearCommunicationDevice() {
        audioManager.clearCommunicationDevice()
    }

    @Suppress("DEPRECATION")
    override fun clearLegacyAudio() {
        var failure: Exception? = null
        try {
            audioManager.isBluetoothScoOn = false
        } catch (error: Exception) {
            failure = error
        }
        try {
            audioManager.stopBluetoothSco()
        } catch (error: Exception) {
            if (failure == null) {
                failure = error
            }
        }
        failure?.let { throw it }
    }

    override fun setModeNormal() {
        audioManager.mode = AudioManager.MODE_NORMAL
    }

    @Suppress("DEPRECATION")
    private fun routeLegacyAudio() {
        audioManager.startBluetoothSco()
        audioManager.isBluetoothScoOn = true
    }
}

@SuppressLint("MissingPermission")
class BluetoothAudioRouter internal constructor(
    private val routeController: BluetoothAudioRouteController,
) : VoiceSessionAudioRouter {
    constructor(context: Context) : this(
        AndroidBluetoothAudioRouteController(
            context.applicationContext.getSystemService(AudioManager::class.java),
        ),
    )

    private val lock = Any()
    private val owners = mutableSetOf<String>()
    private var routeDirty = false

    override fun acquire(owner: String) {
        synchronized(lock) {
            if (owners.contains(owner) && !routeDirty) {
                return
            }
            // A partial clear/mode failure makes the route unusable until it is explicitly
            // re-established. New work never starts merely because another owner is present.
            if (owners.isEmpty() || routeDirty) {
                routeAudioLocked()
            }
            owners.add(owner)
        }
    }

    override fun release(owner: String) {
        synchronized(lock) {
            if (!owners.contains(owner)) {
                return
            }
            if (owners.size > 1) {
                // Other owners are using the route: never clear underneath them. The dirty
                // recovery branch is defensive; acquire normally restores it before adding B.
                if (routeDirty) {
                    routeAudioLocked()
                }
                owners.remove(owner)
                return
            }
            if (!clearAudioRoute()) {
                routeDirty = true
                // Keep both owner and dirty state so no later acquire can skip re-routing.
                throw IllegalStateException("Unable to clear the Bluetooth communication route")
            }
            owners.remove(owner)
            routeDirty = false
        }
    }

    /** Application shutdown and manual retry boundary for owners retained after a failed clear. */
    fun close() {
        val retained = synchronized(lock) { owners.toList() }
        retained.forEach { owner ->
            try {
                release(owner)
            } catch (_: Exception) {
                // The owner and dirty route stay retained for a later close/acquire retry.
            }
        }
        val clearEmptyRoute = synchronized(lock) { owners.isEmpty() && routeDirty }
        if (clearEmptyRoute) {
            val cleared = synchronized(lock) { clearAudioRoute() }
            if (cleared) {
                synchronized(lock) { routeDirty = false }
            }
        }
    }

    private fun routeAudioLocked() {
        try {
            routeController.routeAudio()
            routeDirty = false
        } catch (error: Exception) {
            routeDirty = true
            throw IllegalStateException("Unable to establish the Bluetooth communication route", error)
        }
    }

    private fun clearAudioRoute(): Boolean {
        var cleared = true
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                routeController.clearCommunicationDevice()
            } else {
                routeController.clearLegacyAudio()
            }
        } catch (_: Exception) {
            cleared = false
        }
        try {
            routeController.setModeNormal()
        } catch (_: Exception) {
            cleared = false
        }
        return cleared
    }
}
