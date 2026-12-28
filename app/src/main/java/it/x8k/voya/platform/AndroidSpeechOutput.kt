package it.x8k.voya.platform

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import it.x8k.voya.core.SpeechOutput
import it.x8k.voya.core.SpeechTextSanitizer
import java.util.Locale

class AndroidSpeechOutput(
    context: Context,
    private val audioRouter: BluetoothAudioRouter,
) : SpeechOutput {
    private data class SpeechRequest(
        val text: String,
        val onStart: () -> Unit,
        val onFinish: () -> Unit,
    )

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val owner = "tts-${System.identityHashCode(this)}"
    private var engine: TextToSpeech? = null
    private var ready = false
    private var pendingRequest: SpeechRequest? = null
    private var activeRequest: SpeechRequest? = null
    private var routeHeld = false
    private var utteranceSequence = 0
    private var activeUtteranceId: String? = null

    override fun speak(text: String) {
        speak(text, onStart = {}, onFinish = {})
    }

    override fun speak(text: String, onStart: () -> Unit, onFinish: () -> Unit) {
        mainHandler.post {
            val request = SpeechRequest(SpeechTextSanitizer.sanitize(text), onStart, onFinish)
            if (request.text.isEmpty()) {
                onFinish()
                return@post
            }
            if (ready) {
                speakNow(request)
            } else {
                pendingRequest?.onFinish?.invoke()
                pendingRequest = request
                if (engine == null) {
                    engine = TextToSpeech(appContext) { status ->
                        mainHandler.post { onEngineReady(status) }
                    }
                }
            }
        }
    }

    override fun stop() {
        mainHandler.post {
            val pending = pendingRequest
            pendingRequest = null
            val active = activeRequest
            val utteranceId = activeUtteranceId
            activeRequest = null
            activeUtteranceId = null
            if (utteranceId != null) {
                try {
                    engine?.stop()
                } catch (_: Exception) {
                    // Il routing viene comunque rilasciato.
                }
            }
            releaseRoute()
            pending?.onFinish?.invoke()
            active?.onFinish?.invoke()
        }
    }

    private fun onEngineReady(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        val pending = pendingRequest
        pendingRequest = null
        if (!ready) {
            val failedEngine = engine
            engine = null
            try {
                failedEngine?.shutdown()
            } catch (_: Exception) {
                // Una nuova richiesta potrà ripetere l'inizializzazione.
            }
            pending?.onFinish?.invoke()
            return
        }
        engine?.setLanguage(Locale.ITALY)
        engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                mainHandler.post {
                    if (utteranceId == activeUtteranceId) {
                        activeRequest?.onStart?.invoke()
                    }
                }
            }

            override fun onDone(utteranceId: String?) {
                mainHandler.post { finishUtterance(utteranceId) }
            }

            override fun onError(utteranceId: String?) {
                mainHandler.post { finishUtterance(utteranceId) }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                mainHandler.post { finishUtterance(utteranceId) }
            }
        })
        if (pending != null) {
            speakNow(pending)
        }
    }

    private fun speakNow(request: SpeechRequest) {
        val currentEngine = engine ?: run {
            request.onFinish()
            return
        }
        if (activeUtteranceId != null) {
            try {
                currentEngine.stop()
            } catch (_: Exception) {
                // La nuova utterance sostituisce comunque la precedente.
            }
        }
        finishActiveUtterance()

        val utteranceId = "voya-command-${++utteranceSequence}"
        activeUtteranceId = utteranceId
        activeRequest = request
        audioRouter.acquire(owner)
        routeHeld = true
        val parameters = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_VOICE_CALL)
        }
        val result = try {
            currentEngine.speak(
                request.text,
                TextToSpeech.QUEUE_FLUSH,
                parameters,
                utteranceId,
            )
        } catch (_: Exception) {
            TextToSpeech.ERROR
        }
        if (result == TextToSpeech.ERROR) {
            finishUtterance(utteranceId)
        }
    }

    private fun finishUtterance(utteranceId: String?) {
        if (utteranceId == null || utteranceId != activeUtteranceId) {
            return
        }
        finishActiveUtterance()
    }

    private fun finishActiveUtterance() {
        val active = activeRequest
        activeRequest = null
        activeUtteranceId = null
        releaseRoute()
        active?.onFinish?.invoke()
    }

    private fun releaseRoute() {
        if (routeHeld) {
            audioRouter.release(owner)
            routeHeld = false
        }
    }
}
