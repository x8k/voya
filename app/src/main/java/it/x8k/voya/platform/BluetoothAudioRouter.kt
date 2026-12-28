package it.x8k.voya.platform

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

@SuppressLint("MissingPermission")
class BluetoothAudioRouter(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val lock = Any()
    private val owners = mutableSetOf<String>()

    fun acquire(owner: String) {
        synchronized(lock) {
            if (owners.add(owner) && owners.size == 1) {
                routeAudio()
            }
        }
    }

    fun release(owner: String) {
        synchronized(lock) {
            if (owners.remove(owner) && owners.isEmpty()) {
                clearAudioRoute()
            }
        }
    }

    private fun routeAudio() {
        try {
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
        } catch (_: Exception) {
            // Il flusso voce resta disponibile sul dispositivo di comunicazione predefinito.
        }
    }

    private fun clearAudioRoute() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                clearLegacyAudio()
            }
        } catch (_: Exception) {
            // Non resta altro da rilasciare se Android ha revocato l'accesso Bluetooth.
        } finally {
            audioManager.mode = AudioManager.MODE_NORMAL
        }
    }

    @Suppress("DEPRECATION")
    private fun routeLegacyAudio() {
        audioManager.startBluetoothSco()
        audioManager.isBluetoothScoOn = true
    }

    @Suppress("DEPRECATION")
    private fun clearLegacyAudio() {
        audioManager.isBluetoothScoOn = false
        audioManager.stopBluetoothSco()
    }
}
