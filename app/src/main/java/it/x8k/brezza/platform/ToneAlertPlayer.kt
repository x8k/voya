package it.x8k.brezza.platform

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import it.x8k.brezza.core.AlertPlayer

class ToneAlertPlayer : AlertPlayer {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var generator: ToneGenerator? = null

    override fun playNotificationAlert() {
        mainHandler.post {
            val current = generator ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
                .also { generator = it }
            current.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
            mainHandler.postDelayed({
                current.startTone(ToneGenerator.TONE_PROP_ACK, 220)
            }, 260)
        }
    }
}
