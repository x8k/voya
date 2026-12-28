package it.x8k.voya.platform

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import it.x8k.voya.core.SpeechOutput
import java.util.Locale

class AndroidSpeechOutput(
    context: Context,
    private val audioRouter: BluetoothAudioRouter,
) : SpeechOutput {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val owner = "tts-${System.identityHashCode(this)}"
    private var engine: TextToSpeech? = null
    private var ready = false
    private var pendingText: String? = null
    private var routeHeld = false
    private var utteranceSequence = 0
    private var activeUtteranceId: String? = null

    override fun speak(text: String) {
        mainHandler.post {
            if (ready) {
                speakNow(text)
            } else {
                pendingText = text
                if (engine == null) {
                    engine = TextToSpeech(appContext) { status ->
                        mainHandler.post { onEngineReady(status) }
                    }
                }
            }
        }
    }

    private fun onEngineReady(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        if (!ready) {
            pendingText = null
            return
        }
        engine?.setLanguage(Locale.ITALY)
        engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                mainHandler.post { releaseRoute(utteranceId) }
            }

            override fun onError(utteranceId: String?) {
                mainHandler.post { releaseRoute(utteranceId) }
            }
        })
        pendingText?.let {
            pendingText = null
            speakNow(it)
        }
    }

    private fun speakNow(text: String) {
        val currentEngine = engine ?: return
        val utteranceId = "voya-command-${++utteranceSequence}"
        activeUtteranceId = utteranceId
        audioRouter.acquire(owner)
        routeHeld = true
        val parameters = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_VOICE_CALL)
        }
        val result = try {
            currentEngine.speak(
                text,
                TextToSpeech.QUEUE_FLUSH,
                parameters,
                utteranceId,
            )
        } catch (_: Exception) {
            releaseRoute(utteranceId)
            return
        }
        if (result == TextToSpeech.ERROR) {
            releaseRoute(utteranceId)
        }
    }

    private fun releaseRoute(utteranceId: String? = null) {
        if (utteranceId != null && utteranceId != activeUtteranceId) {
            return
        }
        if (routeHeld) {
            audioRouter.release(owner)
            routeHeld = false
        }
        activeUtteranceId = null
    }
}
