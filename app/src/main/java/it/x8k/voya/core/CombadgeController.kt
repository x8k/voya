package it.x8k.voya.core

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class CombadgeController(
    private val speechInput: SpeechInput,
    private val gatewayProvider: AssistantGatewayProvider,
    directiveHandlerFactory: (SpeechOutput) -> DirectiveHandler,
    private val speechOutput: SpeechOutput,
    private val store: PendingNotificationStore,
    private val notificationWindow: NotificationInteractionWindow,
    private val policy: VoiceCommandPolicy = VoiceCommandPolicy(),
    private val ioExecutor: Executor,
    private val callbackExecutor: Executor,
) {
    data class SessionToken internal constructor(internal val id: Long)

    private val stateLock = Any()
    private val listening = AtomicBoolean(false)
    private val bargeInListening = AtomicBoolean(false)
    private val notificationReadAllowed = AtomicBoolean(false)
    private val speechGeneration = AtomicInteger(0)
    private val sessionSequence = AtomicLong(0)
    private var currentSession: SessionToken? = null

    @Volatile
    private var speaking = false

    @Volatile
    private var bargeInTriggered = false

    private val sessionSpeechOutput = object : SpeechOutput {
        override fun speak(text: String) {
            speakChecked(text, onStart = {}, onComplete = {})
        }

        override fun speak(text: String, onStart: () -> Unit, onFinish: () -> Unit) {
            speakChecked(text, onStart) { onFinish() }
        }

        override fun speakChecked(
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            val immediateResult = synchronized(stateLock) {
                val token = currentSession ?: return@synchronized SpeechResult.STOPPED
                speakWithBargeInLocked(text, token, onStart, onComplete)
            }
            if (immediateResult != null) {
                onComplete(immediateResult)
            }
        }

        override fun stop() = interrupt()
    }
    private val directiveHandler = directiveHandlerFactory(sessionSpeechOutput)

    fun captureNotificationInteraction(): Boolean = synchronized(stateLock) {
        if (listening.get()) false else notificationWindow.consume()
    }

    fun onCombadgePressed(): SessionToken? = synchronized(stateLock) {
        if (listening.get()) {
            return@synchronized null
        }
        startSessionLocked(notificationWindow.consume())
    }

    fun onCombadgePressed(allowNotificationRead: Boolean): SessionToken? = synchronized(stateLock) {
        if (listening.get()) {
            return@synchronized null
        }
        startSessionLocked(allowNotificationRead)
    }

    private fun startSessionLocked(allowNotificationRead: Boolean): SessionToken {
        val token = SessionToken(sessionSequence.incrementAndGet())
        currentSession = token
        listening.set(true)
        resetSpeechLocked()
        val inputGeneration = speechGeneration.get()
        notificationReadAllowed.set(allowNotificationRead && store.hasUnread())
        speechInput.startListening(
            onTranscript = { transcript -> completeCommand(token, inputGeneration, transcript) },
            onError = { failCommand(token, inputGeneration) },
        )
        return token
    }

    private fun completeCommand(token: SessionToken, inputGeneration: Int, transcript: String) {
        synchronized(stateLock) {
            if (!isCurrentCommandLocked(token, inputGeneration)) {
                return@synchronized
            }
            listening.set(false)
            handleTranscriptLocked(transcript, token)
        }
    }

    private fun failCommand(token: SessionToken, inputGeneration: Int) {
        synchronized(stateLock) {
            if (!isCurrentCommandLocked(token, inputGeneration)) {
                return@synchronized
            }
            listening.set(false)
            notificationReadAllowed.set(false)
            speak("Non ho capito. Riprova.", token, speechGeneration.get())
        }
    }

    private fun isCurrentCommandLocked(token: SessionToken, inputGeneration: Int): Boolean =
        currentSession == token && inputGeneration == speechGeneration.get()

    fun onTranscript(transcript: String) {
        synchronized(stateLock) {
            val wasListening = listening.getAndSet(false)
            if (wasListening || speaking || bargeInListening.get()) {
                resetSpeechLocked()
            } else {
                speechGeneration.incrementAndGet()
            }
            val token = SessionToken(sessionSequence.incrementAndGet())
            currentSession = token
            handleTranscriptLocked(transcript, token)
        }
    }

    private fun handleTranscriptLocked(transcript: String, token: SessionToken) {
        if (currentSession != token) {
            return
        }
        val allowNotificationRead = notificationReadAllowed.getAndSet(false)
        when (val command = policy.evaluate(transcript)) {
            is VoiceCommand.Assistant -> interpret(
                command.command,
                allowNotificationRead,
                token,
                speechGeneration.get(),
            )
            VoiceCommand.RequestCommand -> speak("Dimmi il comando.", token, speechGeneration.get())
        }
    }

    fun interrupt() {
        synchronized(stateLock) {
            stopInternalLocked(stopSharedOutput = true)
        }
    }

    fun stop() {
        synchronized(stateLock) {
            stopInternalLocked(stopSharedOutput = speaking)
        }
    }

    fun currentSessionToken(): SessionToken? = synchronized(stateLock) {
        currentSession
    }

    fun isCurrentSession(token: SessionToken): Boolean = synchronized(stateLock) {
        currentSession == token
    }

    fun stopSession(token: SessionToken): Boolean = synchronized(stateLock) {
        if (currentSession != token) {
            return@synchronized false
        }
        stopInternalLocked(stopSharedOutput = speaking)
        true
    }

    private fun stopInternalLocked(stopSharedOutput: Boolean) {
        val wasSpeaking = speaking
        listening.set(false)
        notificationReadAllowed.set(false)
        speaking = false
        bargeInListening.set(false)
        bargeInTriggered = false
        speechGeneration.incrementAndGet()
        currentSession = null
        speechInput.stop()
        if (stopSharedOutput || wasSpeaking) {
            speechOutput.stop()
        }
    }

    private fun resetSpeechLocked() {
        speaking = false
        bargeInListening.set(false)
        bargeInTriggered = false
        speechGeneration.incrementAndGet()
        speechInput.stop()
        speechOutput.stop()
    }

    private fun interpret(
        command: String,
        allowNotificationRead: Boolean,
        token: SessionToken,
        requestGeneration: Int,
    ) {
        ioExecutor.execute {
            if (!isCurrentRequest(token, requestGeneration)) {
                return@execute
            }
            try {
                val canReadNotification = allowNotificationRead && store.hasUnread()
                val directive = gatewayProvider.get().interpret(
                    command,
                    AssistantContext(
                        hasPendingNotification = store.hasUnread(),
                        allowNotificationRead = canReadNotification,
                    ),
                )
                if (!isCurrentRequest(token, requestGeneration)) {
                    return@execute
                }
                if (directive == AssistantDirective.ReadLatestNotification && !canReadNotification) {
                    dispatch(
                        AssistantDirective.Speak(
                            "Per leggere la notifica, premi il pulsante entro 4 secondi dal segnale.",
                        ),
                        token,
                        requestGeneration,
                    )
                } else {
                    dispatch(directive, token, requestGeneration)
                }
            } catch (error: AssistantException) {
                if (isCurrentRequest(token, requestGeneration)) {
                    speak(
                        error.userMessage ?: "Il servizio Mistral non è raggiungibile.",
                        token,
                        requestGeneration,
                    )
                }
            }
        }
    }

    private fun isCurrentRequest(token: SessionToken, requestGeneration: Int): Boolean =
        synchronized(stateLock) {
            isCurrentRequestLocked(token, requestGeneration)
        }

    private fun isCurrentRequestLocked(token: SessionToken, requestGeneration: Int): Boolean =
        currentSession == token && requestGeneration == speechGeneration.get()

    private fun dispatch(
        directive: AssistantDirective,
        token: SessionToken,
        requestGeneration: Int,
    ) {
        callbackExecutor.execute {
            synchronized(stateLock) {
                if (!isCurrentRequestLocked(token, requestGeneration)) {
                    return@synchronized
                }
                directiveHandler.handle(directive)
            }
        }
    }

    private fun speak(text: String, token: SessionToken, requestGeneration: Int) {
        callbackExecutor.execute {
            synchronized(stateLock) {
                if (!isCurrentRequestLocked(token, requestGeneration)) {
                    return@synchronized
                }
                sessionSpeechOutput.speak(text)
            }
        }
    }

    private fun speakWithBargeInLocked(
        text: String,
        token: SessionToken,
        onStart: () -> Unit,
        onComplete: (SpeechResult) -> Unit,
    ): SpeechResult? {
        if (currentSession != token) {
            return SpeechResult.STOPPED
        }
        val sanitized = SpeechTextSanitizer.sanitize(text)
        if (sanitized.isEmpty()) {
            return SpeechResult.DONE
        }
        val generation = speechGeneration.incrementAndGet()
        if (bargeInListening.getAndSet(false)) {
            speechInput.stop()
        }
        bargeInTriggered = false
        speaking = true
        var completed = false
        try {
            speechOutput.speakChecked(
                sanitized,
                onStart = {
                    onSpeechStart(token, generation)
                    onStart()
                },
                onComplete = { result ->
                    completed = true
                    onSpeechFinish(token, generation)
                    onComplete(result)
                },
            )
        } catch (_: Exception) {
            if (!completed) {
                onSpeechFinish(token, generation)
                return SpeechResult.ERROR
            }
        }
        return null
    }

    private fun onSpeechStart(token: SessionToken, generation: Int) {
        synchronized(stateLock) {
            if (!isCurrentSpeechLocked(token, generation) || !speaking || listening.get()) {
                return@synchronized
            }
            startBargeIn(token, generation)
        }
    }

    private fun onSpeechFinish(token: SessionToken, generation: Int) {
        synchronized(stateLock) {
            if (!isCurrentSpeechLocked(token, generation)) {
                return@synchronized
            }
            speaking = false
            if (!bargeInTriggered && bargeInListening.getAndSet(false)) {
                speechInput.stop()
            }
        }
    }

    private fun startBargeIn(token: SessionToken, generation: Int) {
        synchronized(stateLock) {
            if (!isCurrentSpeechLocked(token, generation) ||
                !bargeInListening.compareAndSet(false, true)
            ) {
                return@synchronized
            }
            bargeInTriggered = false
            try {
                speechInput.startListening(
                    onTranscript = { transcript -> onBargeInTranscript(token, generation, transcript) },
                    onPartialTranscript = { transcript -> onBargeInPartial(token, generation, transcript) },
                    onError = { onBargeInError(token, generation) },
                )
            } catch (_: Exception) {
                onBargeInError(token, generation)
            }
        }
    }

    private fun onBargeInPartial(token: SessionToken, generation: Int, transcript: String) {
        synchronized(stateLock) {
            if (!isCurrentBargeInLocked(token, generation) ||
                !WakeWordDetector.containsWakeWord(transcript)
            ) {
                return@synchronized
            }
            stopTalkingLocked(token, generation)
        }
    }

    private fun onBargeInTranscript(token: SessionToken, generation: Int, transcript: String) {
        synchronized(stateLock) {
            if (!isCurrentSpeechLocked(token, generation) ||
                !bargeInListening.compareAndSet(true, false)
            ) {
                return@synchronized
            }
            val shouldHandle = bargeInTriggered || WakeWordDetector.containsWakeWord(transcript)
            bargeInTriggered = false
            if (shouldHandle) {
                if (speaking) {
                    speaking = false
                    speechOutput.stop()
                }
                handleTranscriptLocked(transcript, token)
            } else if (speaking && isCurrentSpeechLocked(token, generation)) {
                startBargeIn(token, generation)
            }
        }
    }

    private fun onBargeInError(token: SessionToken, generation: Int) {
        synchronized(stateLock) {
            if (!isCurrentSpeechLocked(token, generation)) {
                return@synchronized
            }
            bargeInListening.set(false)
            bargeInTriggered = false
        }
    }

    private fun stopTalkingLocked(token: SessionToken, generation: Int) {
        if (!isCurrentSpeechLocked(token, generation)) {
            return
        }
        bargeInTriggered = true
        if (speaking) {
            speaking = false
            speechOutput.stop()
        }
    }

    private fun isCurrentSpeechLocked(token: SessionToken, generation: Int): Boolean =
        currentSession == token && generation == speechGeneration.get()

    private fun isCurrentBargeInLocked(token: SessionToken, generation: Int): Boolean =
        isCurrentSpeechLocked(token, generation) && bargeInListening.get()
}
