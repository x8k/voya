package it.x8k.voya.platform

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import it.x8k.voya.core.SpeechInput
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AndroidSpeechInput internal constructor(
    private val context: Context,
    private val recognizerFactory: RecognizerFactory,
    private val recognitionAvailable: () -> Boolean,
) : SpeechInput {
    constructor(context: Context) : this(
        context,
        RecognizerFactory {
            SystemRecognizerController(SpeechRecognizer.createSpeechRecognizer(context))
        },
        { SpeechRecognizer.isRecognitionAvailable(context) },
    )

    internal interface RecognizerController {
        fun setRecognitionListener(listener: RecognitionListener)
        fun startListening(intent: Intent)
        fun stopListening()
        fun destroy()
    }

    internal fun interface RecognizerFactory {
        fun create(): RecognizerController
    }

    private class ActiveOwner(
        val owner: Any,
        val generation: Int,
    )

    private class Request(
        val generation: Int,
        val owner: Any?,
        val fence: (() -> Boolean)?,
        val onTranscript: (String) -> Unit,
        val onPartialTranscript: (String) -> Unit,
        val onError: () -> Unit,
        val onBeginningOfSpeech: () -> Unit = {},
        val onEndOfSpeech: () -> Unit = {},
    ) {
        var recognizerController: RecognizerController? = null

        fun atGeneration(newGeneration: Int) = Request(
            newGeneration,
            owner,
            fence,
            onTranscript,
            onPartialTranscript,
            onError,
            onBeginningOfSpeech,
            onEndOfSpeech,
        ).also { it.recognizerController = recognizerController }
    }

    private class StopDispatch(
        val recognizer: RecognizerController?,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val stateLock = Any()
    private val generation = AtomicInteger(0)
    private val closed = AtomicBoolean(false)

    @Volatile
    private var activeOwner: ActiveOwner? = null
    private var recognizer: RecognizerController? = null
    private val pendingDestroy = mutableSetOf<RecognizerController>()

    override fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit) {
        startListening(onTranscript, {}, onError)
    }

    override fun startListening(
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onError: () -> Unit,
    ) {
        startInternal(
            owner = null,
            fence = null,
            onTranscript = onTranscript,
            onPartialTranscript = onPartialTranscript,
            onError = onError,
        )
    }

    override fun startOwned(
        owner: Any,
        fence: () -> Boolean,
        onTranscript: (String) -> Unit,
        onError: () -> Unit,
    ) {
        startOwned(
            owner = owner,
            fence = fence,
            onTranscript = onTranscript,
            onPartialTranscript = {},
            onError = onError,
        )
    }

    override fun startOwned(
        owner: Any,
        fence: () -> Boolean,
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onError: () -> Unit,
    ) {
        startInternal(owner, fence, onTranscript, onPartialTranscript, onError)
    }

    override fun startOwned(
        owner: Any,
        fence: () -> Boolean,
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onError: () -> Unit,
        onBeginningOfSpeech: () -> Unit,
        onEndOfSpeech: () -> Unit,
    ) {
        startInternal(
            owner = owner,
            fence = fence,
            onTranscript = onTranscript,
            onPartialTranscript = onPartialTranscript,
            onError = onError,
            onBeginningOfSpeech = onBeginningOfSpeech,
            onEndOfSpeech = onEndOfSpeech,
        )
    }

    private fun startInternal(
        owner: Any?,
        fence: (() -> Boolean)?,
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onError: () -> Unit,
        onBeginningOfSpeech: () -> Unit = {},
        onEndOfSpeech: () -> Unit = {},
    ) {
        if (closed.get()) {
            return
        }
        // This is only a fast path. The fence is checked again under stateLock below so a
        // replacement published between the two checks cannot be overtaken by this caller.
        if (owner != null && fence != null && !fence()) {
            return
        }
        val requestGeneration = synchronized(stateLock) {
            if (closed.get() || (owner != null && fence != null && !fence())) {
                null
            } else {
                // Only the contracted nonblocking atomic fence may run under stateLock. No
                // recognizer, callback, or other external call is made in this critical section.
                val newGeneration = generation.incrementAndGet()
                activeOwner = owner?.let { ActiveOwner(it, newGeneration) }
                newGeneration
            }
        } ?: return
        val request = Request(
            requestGeneration,
            owner,
            fence,
            onTranscript,
            onPartialTranscript,
            onError,
            onBeginningOfSpeech,
            onEndOfSpeech,
        )
        mainHandler.post { startPosted(request) }
    }

    private fun startPosted(request: Request) {
        // Recheck both generation/owner and the fence at actual main execution. In particular,
        // do not destroy the current recognizer before this check: it may belong to a replacement.
        if (!isDispatchable(request)) {
            abandonStart(request)
            return
        }
        val destroyTargets = synchronized(stateLock) {
            (pendingDestroy + listOfNotNull(recognizer)).distinct()
        }
        var destroyFailed = false
        destroyTargets.forEach { target ->
            if (!destroyRecognizer(target)) {
                destroyFailed = true
            }
        }
        if (destroyFailed) {
            failStart(request, null)
            return
        }
        var failedRecognizer: RecognizerController? = null
        try {
            if (!isDispatchable(request)) {
                abandonStart(request)
                return
            }
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                failStart(request, null)
                return
            }
            if (request.owner != null && !isDispatchable(request)) {
                abandonStart(request)
                return
            }
            if (!recognitionAvailable()) {
                failStart(request, null)
                return
            }
            if (!isDispatchable(request)) {
                abandonStart(request)
                return
            }
            val created = recognizerFactory.create()
            failedRecognizer = created
            recognizer = created
            request.recognizerController = created
            if (request.owner != null && !isDispatchable(request)) {
                abandonStart(request, created)
                return
            }
            created.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() {
                    mainHandler.post { deliverBeginningOfSpeech(request) }
                }
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    mainHandler.post { deliverEndOfSpeech(request) }
                }
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onPartialResults(partialResults: Bundle?) {
                    val transcript = partialResults.transcript() ?: return
                    mainHandler.post {
                        deliverPartial(request, transcript)
                    }
                }

                override fun onError(error: Int) {
                    postError(request)
                }

                override fun onResults(results: Bundle) {
                    val transcript = results.transcript()
                    mainHandler.post {
                        if (transcript.isNullOrBlank()) {
                            deliverError(request)
                        } else {
                            deliverTranscript(request, transcript)
                        }
                    }
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "it-IT")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            if (!isDispatchable(request)) {
                abandonStart(request, created)
                return
            }
            created.startListening(intent)
        } catch (_: Exception) {
            failStart(request, failedRecognizer)
        }
    }

    override fun stop() {
        val stopGeneration = synchronized(stateLock) {
            val newGeneration = generation.incrementAndGet()
            activeOwner = null
            newGeneration
        }
        mainHandler.post {
            if (isCurrentGeneration(stopGeneration)) {
                val current = recognizer
                try {
                    current?.stopListening()
                } catch (_: Exception) {
                    destroyRecognizer(current)
                }
            }
        }
    }

    override fun stopOwned(owner: Any) {
        val stopGeneration = synchronized(stateLock) {
            val active = activeOwner
            if (closed.get() || active == null || active.owner !== owner ||
                active.generation != generation.get()
            ) {
                null
            } else {
                // Keep the owner tag on the invalidating generation until the posted stop has
                // revalidated it. A newer start changes either value and wins the race.
                val newGeneration = generation.incrementAndGet()
                activeOwner = ActiveOwner(owner, newGeneration)
                newGeneration
            }
        } ?: return
        mainHandler.post {
            val dispatch = synchronized(stateLock) {
                val active = activeOwner
                if (closed.get() || generation.get() != stopGeneration || active == null ||
                    active.generation != stopGeneration || active.owner !== owner
                ) {
                    null
                } else {
                    activeOwner = null
                    StopDispatch(recognizer)
                }
            } ?: return@post
            val current = dispatch.recognizer
            try {
                current?.stopListening()
            } catch (_: Exception) {
                destroyRecognizer(current)
            }
        }
    }

    override fun cancelOwned(owner: Any) {
        val cancelGeneration = synchronized(stateLock) {
            val active = activeOwner
            if (closed.get() || active == null || active.owner !== owner ||
                active.generation != generation.get()
            ) {
                null
            } else {
                val newGeneration = generation.incrementAndGet()
                activeOwner = ActiveOwner(owner, newGeneration)
                newGeneration
            }
        } ?: return
        mainHandler.post {
            val dispatch = synchronized(stateLock) {
                val active = activeOwner
                if (closed.get() || generation.get() != cancelGeneration || active == null ||
                    active.generation != cancelGeneration || active.owner !== owner
                ) {
                    null
                } else {
                    activeOwner = null
                    StopDispatch(recognizer)
                }
            } ?: return@post
            val current = dispatch.recognizer
            try {
                current?.stopListening()
            } catch (_: Exception) {
                // Destroy is still required after a stop failure.
            }
            destroyRecognizerWithRetry(current)
        }
    }

    override fun close() {
        synchronized(stateLock) {
            if (!closed.get()) {
                closed.set(true)
                generation.incrementAndGet()
                activeOwner = null
            }
        }
        // Keep the retry behavior of the legacy close: every call posts a cleanup attempt.
        mainHandler.post {
            val targets = synchronized(stateLock) {
                (pendingDestroy + listOfNotNull(recognizer)).distinct()
            }
            targets.forEach(::destroyRecognizer)
        }
    }

    private fun failStart(
        request: Request,
        failedRecognizer: RecognizerController?,
    ) {
        if (!passesFence(request)) {
            abandonStart(request, failedRecognizer)
            return
        }
        val errorRequest = synchronized(stateLock) {
            if (!isCurrentLocked(request)) {
                null
            } else {
                val errorGeneration = generation.incrementAndGet()
                activeOwner = request.owner?.let { ActiveOwner(it, errorGeneration) }
                request.atGeneration(errorGeneration)
            }
        }
        // Recognizer destruction is external work and must remain outside stateLock.
        destroyRecognizer(failedRecognizer)
        if (errorRequest != null) {
            mainHandler.post {
                deliverStartError(errorRequest)
            }
        }
    }

    private fun deliverStartError(request: Request) {
        if (!isDispatchable(request)) {
            return
        }
        // Unlike recognizer terminal callbacks, start failures already consumed their generation
        // in failStart. Retire only an accepted callback; rejection must leave cleanup armed.
        if (passesFence(request) && !closed.get() && retireIfCurrent(request)) {
            request.onError()
        }
    }

    private fun postError(request: Request) {
        mainHandler.post {
            deliverError(request)
        }
    }

    private fun deliverBeginningOfSpeech(request: Request) {
        if (!isDispatchable(request)) {
            return
        }
        // Nonterminal: no generation claim, owner retirement, or final/error consumption.
        request.onBeginningOfSpeech()
    }

    private fun deliverEndOfSpeech(request: Request) {
        if (!isDispatchable(request)) {
            return
        }
        // The final result may still arrive afterward through the normal terminal path.
        request.onEndOfSpeech()
    }

    private fun deliverPartial(request: Request, transcript: String) {
        if (!isDispatchable(request)) {
            return
        }
        request.onPartialTranscript(transcript)
    }

    private fun deliverError(request: Request) {
        if (!isDispatchable(request)) {
            return
        }
        val claimed = claimTerminal(request) ?: return
        var accepted = false
        try {
            accepted = passesFence(claimed) && !closed.get() && retireIfCurrent(claimed)
        } finally {
            destroyTerminalRecognizer(
                request = claimed,
                accepted = accepted,
                onAccepted = { request.onError() },
                onDestroyFailed = { request.onError() },
            )
        }
    }

    private fun deliverTranscript(
        request: Request,
        transcript: String,
    ) {
        if (!isDispatchable(request)) {
            return
        }
        val claimed = claimTerminal(request) ?: return
        var accepted = false
        try {
            accepted = passesFence(claimed) && !closed.get() && retireIfCurrent(claimed)
        } finally {
            destroyTerminalRecognizer(
                request = claimed,
                accepted = accepted,
                onAccepted = { request.onTranscript(transcript) },
                onDestroyFailed = { request.onError() },
            )
        }
    }

    private fun destroyTerminalRecognizer(
        request: Request,
        accepted: Boolean,
        onAccepted: () -> Unit,
        onDestroyFailed: () -> Unit,
        attemptsRemaining: Int = DESTROY_ATTEMPTS,
    ) {
        val controller = request.recognizerController
        if (controller == null) {
            deliverTerminalIfCurrent(request, accepted, onAccepted)
            return
        }
        if (destroyRecognizer(controller)) {
            // Transcript/client processing starts only after this exact recognizer is destroyed.
            deliverTerminalIfCurrent(request, accepted, onAccepted)
            return
        }
        if (attemptsRemaining > 1) {
            mainHandler.post {
                val stillPending = synchronized(stateLock) { pendingDestroy.contains(controller) }
                if (!stillPending) {
                    // close() or a replacement already destroyed it and invalidated this delivery.
                    return@post
                }
                destroyTerminalRecognizer(
                    request,
                    accepted,
                    onAccepted,
                    onDestroyFailed,
                    attemptsRemaining - 1,
                )
            }
        } else {
            // Never send a transcript after permanent destroy failure. The error path lets the
            // controller clean up while pendingDestroy retains the exact controller for close/start.
            deliverTerminalIfCurrent(request, accepted, onDestroyFailed)
        }
    }

    private fun deliverTerminalIfCurrent(
        request: Request,
        accepted: Boolean,
        callback: () -> Unit,
    ) {
        if (!accepted || closed.get() || !isCurrentGeneration(request.generation)) {
            return
        }
        // destroy() is external code and may reenter; revalidate both generation and client fence.
        if (passesFence(request)) {
            callback()
        }
    }

    /** Consumes the old generation and preserves its exact controller for terminal cleanup. */
    private fun claimTerminal(request: Request): Request? = synchronized(stateLock) {
        if (!isCurrentLocked(request)) {
            null
        } else {
            val terminalGeneration = generation.incrementAndGet()
            activeOwner = request.owner?.let { ActiveOwner(it, terminalGeneration) }
            request.atGeneration(terminalGeneration)
        }
    }

    /** Atomically revalidates and retires an accepted request without another generation change. */
    private fun retireIfCurrent(request: Request): Boolean = synchronized(stateLock) {
        if (!isCurrentLocked(request)) {
            false
        } else {
            if (request.owner != null) {
                activeOwner = null
            }
            true
        }
    }

    /**
     * Abandons a posted start without touching a newer generation. If this request created a
     * recognizer, that exact controller is destroyed even when a replacement has already won.
     */
    private fun abandonStart(
        request: Request,
        created: RecognizerController? = null,
    ) {
        val current = synchronized(stateLock) {
            val currentRequest = isCurrentLocked(request)
            if (currentRequest && request.owner != null) {
                activeOwner = null
            }
            if (currentRequest && created == null) recognizer else null
        }
        if (created != null) {
            destroyRecognizer(created)
        } else if (current != null) {
            destroyRecognizer(current)
        }
    }

    private fun destroyRecognizerWithRetry(
        controller: RecognizerController?,
        attemptsRemaining: Int = DESTROY_ATTEMPTS,
    ) {
        if (controller == null || destroyRecognizer(controller)) {
            return
        }
        if (attemptsRemaining > 1) {
            // Bounded retry on the same main queue. A failed final attempt leaves the exact
            // recognizer referenced for close() or the next start instead of forgetting it.
            mainHandler.post {
                destroyRecognizerWithRetry(controller, attemptsRemaining - 1)
            }
        }
    }

    private fun destroyRecognizer(controller: RecognizerController?): Boolean {
        if (controller == null) {
            return true
        }
        return try {
            controller.destroy()
            synchronized(stateLock) {
                if (recognizer === controller) {
                    recognizer = null
                }
                pendingDestroy.remove(controller)
            }
            true
        } catch (_: Exception) {
            synchronized(stateLock) {
                // A failed old controller remains reachable even if a callback started a replacement.
                pendingDestroy.add(controller)
            }
            false
        }
    }

    private fun isDispatchable(request: Request): Boolean {
        if (!isCurrent(request)) {
            return false
        }
        // Keep the legacy path's original single generation check. Owned requests additionally
        // revalidate after client fence code, which may reenter owner/generation transitions.
        if (request.owner == null) {
            return true
        }
        // Fences are client code: never invoke them while holding stateLock.
        if (!passesFence(request)) {
            return false
        }
        return isCurrent(request)
    }

    private fun passesFence(request: Request): Boolean = request.fence?.invoke() ?: true

    private fun isCurrent(request: Request): Boolean = synchronized(stateLock) {
        isCurrentLocked(request)
    }

    private fun isCurrentLocked(request: Request): Boolean {
        if (closed.get() || generation.get() != request.generation) {
            return false
        }
        val requestOwner = request.owner ?: return true
        val active = activeOwner
        return active != null && active.generation == request.generation &&
            active.owner === requestOwner
    }

    private fun isCurrentGeneration(requestGeneration: Int): Boolean = synchronized(stateLock) {
        !closed.get() && generation.get() == requestGeneration
    }

    private fun Bundle?.transcript(): String? =
        this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            ?.trim()
            ?.ifEmpty { null }

    private companion object {
        const val DESTROY_ATTEMPTS = 2
    }

    private class SystemRecognizerController(
        private val recognizer: SpeechRecognizer,
    ) : RecognizerController {
        override fun setRecognitionListener(listener: RecognitionListener) {
            recognizer.setRecognitionListener(listener)
        }

        override fun startListening(intent: Intent) {
            recognizer.startListening(intent)
        }

        override fun stopListening() {
            recognizer.stopListening()
        }

        override fun destroy() {
            recognizer.destroy()
        }
    }
}
