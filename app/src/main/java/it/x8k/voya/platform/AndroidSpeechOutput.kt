package it.x8k.voya.platform

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import it.x8k.voya.core.SpeechOutput
import it.x8k.voya.core.SpeechResult
import it.x8k.voya.core.SpeechTextSanitizer
import it.x8k.voya.core.VoiceSessionAudioRouter
import java.util.Locale

class AndroidSpeechOutput(
    context: Context,
    private val audioRouter: VoiceSessionAudioRouter,
) : SpeechOutput {
    private class SpeechRequest(
        val text: String,
        val onStart: () -> Unit,
        val onComplete: (SpeechResult) -> Unit,
        val owner: Any?,
        val fence: (() -> Boolean)?,
    ) {
        var completed = false
    }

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
        speakInternal(text, onStart = {}, onComplete = {})
    }

    override fun speak(text: String, onStart: () -> Unit, onFinish: () -> Unit) {
        speakInternal(text, onStart, onComplete = { onFinish() })
    }

    override fun speakChecked(
        text: String,
        onStart: () -> Unit,
        onComplete: (SpeechResult) -> Unit,
    ) {
        speakInternal(text, onStart, onComplete)
    }

    override fun speakOwned(
        owner: Any,
        fence: () -> Boolean,
        text: String,
        onStart: () -> Unit,
        onComplete: (SpeechResult) -> Unit,
    ) {
        speakInternal(text, onStart, onComplete, owner, fence)
    }

    override fun speakSanitizedOwned(
        owner: Any,
        fence: () -> Boolean,
        text: String,
        onStart: () -> Unit,
        onComplete: (SpeechResult) -> Unit,
    ) {
        speakInternal(text, onStart, onComplete, owner, fence, sanitizeText = false)
    }

    private fun speakInternal(
        text: String,
        onStart: () -> Unit,
        onComplete: (SpeechResult) -> Unit,
        owner: Any? = null,
        fence: (() -> Boolean)? = null,
        sanitizeText: Boolean = true,
    ) {
        mainHandler.post {
            val request = SpeechRequest(
                if (sanitizeText) SpeechTextSanitizer.sanitize(text) else text,
                onStart,
                onComplete,
                owner,
                fence,
            )
            // This check is deliberately at dispatch, not at the public call. A request which
            // became stale while queued must not replace or otherwise disturb current work.
            if (!passesFence(request)) {
                complete(request, SpeechResult.STOPPED)
                return@post
            }
            if (request.text.isEmpty()) {
                complete(request, SpeechResult.DONE)
                return@post
            }
            if (ready) {
                speakNow(request)
            } else {
                val previous = pendingRequest
                pendingRequest = request
                if (previous != null) {
                    complete(previous, SpeechResult.STOPPED)
                }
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
            activeRequest = null
            val utteranceId = activeUtteranceId
            activeUtteranceId = null
            if (utteranceId != null) {
                try {
                    engine?.stop()
                } catch (_: Exception) {
                    // Il routing viene comunque rilasciato.
                }
            }
            releaseRoute()
            if (pending != null) {
                complete(pending, SpeechResult.STOPPED)
            }
            if (active != null) {
                complete(active, SpeechResult.STOPPED)
            }
        }
    }

    override fun stopOwned(owner: Any) {
        mainHandler.post {
            // Do not even inspect fences or callbacks for a mismatched owner. In particular, a
            // legacy request has a null owner and can never be stopped by this owned operation.
            val pending = pendingRequest?.takeIf { it.owner === owner }
            val active = activeRequest?.takeIf { it.owner === owner }
            if (pending == null && active == null) {
                return@post
            }

            if (pending != null) {
                pendingRequest = null
            }
            var utteranceId: String? = null
            if (active != null) {
                activeRequest = null
                utteranceId = activeUtteranceId
                activeUtteranceId = null
            }
            if (active != null && utteranceId != null) {
                try {
                    engine?.stop()
                } catch (_: Exception) {
                    // The owned request is still removed and its route is still released.
                }
            }
            if (active != null) {
                releaseRoute()
            }
            if (pending != null) {
                complete(pending, SpeechResult.STOPPED)
            }
            if (active != null) {
                complete(active, SpeechResult.STOPPED)
            }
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
            if (pending != null) {
                // complete() maps this to STOPPED if the request fence was lost while waiting.
                complete(pending, SpeechResult.ERROR)
            }
            return
        }
        engine?.setLanguage(Locale.ITALY)
        engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                mainHandler.post {
                    val request = activeRequest
                    if (utteranceId == activeUtteranceId && request != null && passesFence(request)) {
                        request.onStart()
                    }
                }
            }

            override fun onDone(utteranceId: String?) {
                mainHandler.post { finishUtterance(utteranceId, SpeechResult.DONE) }
            }

            override fun onError(utteranceId: String?) {
                mainHandler.post { finishUtterance(utteranceId, SpeechResult.ERROR) }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                mainHandler.post { finishUtterance(utteranceId, SpeechResult.ERROR) }
            }
        })
        if (pending != null) {
            // speakNow rechecks the fence after the engine-ready wait.
            speakNow(pending)
        }
    }

    private fun speakNow(request: SpeechRequest) {
        if (request.completed) {
            return
        }
        if (!passesFence(request)) {
            if (pendingRequest === request) {
                pendingRequest = null
            }
            complete(request, SpeechResult.STOPPED)
            return
        }
        if (pendingRequest === request) {
            pendingRequest = null
        }
        val currentEngine = engine
        if (currentEngine == null) {
            complete(request, SpeechResult.ERROR)
            return
        }
        if (activeUtteranceId != null) {
            try {
                currentEngine.stop()
            } catch (_: Exception) {
                // La nuova utterance sostituisce comunque la precedente.
            }
        }
        finishActiveUtterance(SpeechResult.STOPPED)

        // Stopping the previous utterance can run client code through its completion callback.
        // Revalidate before acquiring the route or starting the new engine call.
        if (request.completed) {
            return
        }
        if (!passesFence(request)) {
            complete(request, SpeechResult.STOPPED)
            return
        }

        val utteranceId = "voya-command-${++utteranceSequence}"
        activeUtteranceId = utteranceId
        activeRequest = request
        try {
            audioRouter.acquire(owner)
            routeHeld = true
        } catch (_: Exception) {
            finishActiveUtterance(SpeechResult.ERROR)
            return
        }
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
            finishUtterance(utteranceId, SpeechResult.ERROR)
        }
    }

    private fun finishUtterance(utteranceId: String?, result: SpeechResult) {
        if (utteranceId == null || utteranceId != activeUtteranceId) {
            return
        }
        finishActiveUtterance(result)
    }

    private fun finishActiveUtterance(result: SpeechResult) {
        val active = activeRequest
        activeRequest = null
        activeUtteranceId = null
        releaseRoute()
        if (active != null) {
            // Natural DONE/ERROR is converted to STOPPED here, at main dispatch, if the fence
            // was lost after the engine accepted the utterance.
            complete(active, result)
        }
    }

    private fun complete(request: SpeechRequest, result: SpeechResult) {
        if (request.completed) {
            return
        }
        request.completed = true
        val deliveredResult = if (result != SpeechResult.STOPPED && !passesFence(request)) {
            SpeechResult.STOPPED
        } else {
            result
        }
        request.onComplete(deliveredResult)
    }

    private fun passesFence(request: SpeechRequest): Boolean = request.fence?.invoke() ?: true

    private fun releaseRoute() {
        if (routeHeld) {
            try {
                audioRouter.release(owner)
                routeHeld = false
            } catch (_: Exception) {
                // The router retains ownership; a later utterance or application close retries it.
            }
        }
    }
}
