package it.x8k.voya.platform

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import it.x8k.voya.core.AlertPlayer
import it.x8k.voya.core.VoiceSessionAudioRouter

class ToneAlertPlayer(
    private val audioRouter: VoiceSessionAudioRouter,
) : AlertPlayer {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val owner = "alert-${System.identityHashCode(this)}"
    private var generator: ToneGenerator? = null
    private var generation = 0

    override fun playNotificationAlert() {
        mainHandler.post {
            generation += 1
            val currentGeneration = generation
            try {
                audioRouter.acquire(owner)
            } catch (_: Exception) {
                try {
                    generator?.release()
                } catch (_: Exception) {
                }
                generator = null
                releaseRoute()
                return@post
            }
            val current = try {
                generator ?: ToneGenerator(AudioManager.STREAM_VOICE_CALL, 80)
                    .also { generator = it }
            } catch (_: RuntimeException) {
                releaseRoute()
                return@post
            }
            current.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
            mainHandler.postDelayed({
                if (generation == currentGeneration) {
                    current.startTone(ToneGenerator.TONE_PROP_ACK, 220)
                }
            }, 260)
            mainHandler.postDelayed({
                if (generation == currentGeneration) {
                    generator?.release()
                    generator = null
                    releaseRoute()
                }
            }, 900)
        }
    }

    private fun releaseRoute() {
        try {
            audioRouter.release(owner)
        } catch (_: Exception) {
            // The router retains ownership for a later alert or application close retry.
        }
    }
}
