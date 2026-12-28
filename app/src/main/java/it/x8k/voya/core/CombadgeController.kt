package it.x8k.voya.core

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
    private val onListeningFinished: () -> Unit = {},
) {
    private val listening = AtomicBoolean(false)
    private val bargeInListening = AtomicBoolean(false)
    private val notificationReadAllowed = AtomicBoolean(false)
    private val commandGeneration = AtomicInteger(0)
    private val speechGeneration = AtomicInteger(0)

    @Volatile
    private var speaking = false

    @Volatile
    private var bargeInTriggered = false

    private val sessionSpeechOutput = object : SpeechOutput {
        override fun speak(text: String) = speakWithBargeIn(text)
        override fun stop() = interrupt()
    }
    private val directiveHandler = directiveHandlerFactory(sessionSpeechOutput)

    fun canStartListening(): Boolean = !listening.get()

    fun captureNotificationInteraction(): Boolean =
        if (listening.get()) false else notificationWindow.consume()

    fun onCombadgePressed(): Boolean {
        if (!listening.compareAndSet(false, true)) {
            return false
        }
        startListening(notificationWindow.consume())
        return true
    }

    fun onCombadgePressed(allowNotificationRead: Boolean): Boolean {
        if (!listening.compareAndSet(false, true)) {
            return false
        }
        startListening(allowNotificationRead)
        return true
    }

    private fun startListening(allowNotificationRead: Boolean) {
        resetSpeech()
        val inputGeneration = commandGeneration.incrementAndGet()
        notificationReadAllowed.set(allowNotificationRead && store.hasUnread())
        speechInput.startListening(
            onTranscript = { transcript ->
                if (inputGeneration == commandGeneration.get()) {
                    commandGeneration.incrementAndGet()
                    if (listening.getAndSet(false)) {
                        onListeningFinished()
                    }
                    onTranscript(transcript)
                }
            },
            onError = {
                if (inputGeneration == commandGeneration.get()) {
                    commandGeneration.incrementAndGet()
                    if (listening.getAndSet(false)) {
                        onListeningFinished()
                    }
                    notificationReadAllowed.set(false)
                    speak("Non ho capito. Riprova.")
                }
            },
        )
    }

    fun onTranscript(transcript: String) {
        val wasListening = listening.getAndSet(false)
        if (wasListening) {
            onListeningFinished()
        }
        if (wasListening || speaking || bargeInListening.get()) {
            resetSpeech()
        }
        val allowNotificationRead = notificationReadAllowed.getAndSet(false)
        when (val command = policy.evaluate(transcript)) {
            is VoiceCommand.Assistant -> interpret(command.command, allowNotificationRead)
            VoiceCommand.RequestCommand -> speak("Dimmi il comando.")
        }
    }

    fun interrupt() {
        stopInternal(stopSharedOutput = true)
    }

    fun stop() {
        stopInternal(stopSharedOutput = speaking)
    }

    fun stopListening(): Boolean {
        if (!listening.getAndSet(false)) {
            return false
        }
        notificationReadAllowed.set(false)
        commandGeneration.incrementAndGet()
        speechInput.stop()
        onListeningFinished()
        return true
    }

    private fun stopInternal(stopSharedOutput: Boolean) {
        val wasSpeaking = speaking
        val wasListening = listening.getAndSet(false)
        notificationReadAllowed.set(false)
        speaking = false
        bargeInListening.set(false)
        bargeInTriggered = false
        commandGeneration.incrementAndGet()
        speechGeneration.incrementAndGet()
        speechInput.stop()
        if (stopSharedOutput || wasSpeaking) {
            speechOutput.stop()
        }
        if (wasListening) {
            onListeningFinished()
        }
    }

    private fun resetSpeech() {
        speaking = false
        bargeInListening.set(false)
        bargeInTriggered = false
        commandGeneration.incrementAndGet()
        speechGeneration.incrementAndGet()
        speechInput.stop()
        speechOutput.stop()
    }

    private fun interpret(command: String, allowNotificationRead: Boolean) {
        val requestGeneration = speechGeneration.get()
        ioExecutor.execute {
            if (requestGeneration != speechGeneration.get()) {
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
                if (requestGeneration != speechGeneration.get()) {
                    return@execute
                }
                if (directive == AssistantDirective.ReadLatestNotification && !canReadNotification) {
                    dispatch(
                        AssistantDirective.Speak(
                            "Per leggere la notifica, premi il pulsante entro 4 secondi dal segnale.",
                        ),
                    )
                } else {
                    dispatch(directive)
                }
            } catch (error: AssistantException) {
                if (requestGeneration == speechGeneration.get()) {
                    speak(error.userMessage ?: "Il servizio Mistral non è raggiungibile.")
                }
            }
        }
    }

    private fun dispatch(directive: AssistantDirective) {
        val generation = speechGeneration.get()
        callbackExecutor.execute {
            if (generation == speechGeneration.get()) {
                directiveHandler.handle(directive)
            }
        }
    }

    private fun speak(text: String) {
        val generation = speechGeneration.get()
        callbackExecutor.execute {
            if (generation == speechGeneration.get()) {
                sessionSpeechOutput.speak(text)
            }
        }
    }

    private fun speakWithBargeIn(text: String) {
        val sanitized = SpeechTextSanitizer.sanitize(text)
        if (sanitized.isEmpty()) {
            return
        }
        val generation = speechGeneration.incrementAndGet()
        if (bargeInListening.getAndSet(false)) {
            speechInput.stop()
        }
        bargeInTriggered = false
        speaking = true
        try {
            speechOutput.speak(
                sanitized,
                onStart = { onSpeechStart(generation) },
                onFinish = { onSpeechFinish(generation) },
            )
        } catch (_: Exception) {
            onSpeechFinish(generation)
        }
    }

    private fun onSpeechStart(generation: Int) {
        if (generation != speechGeneration.get() || !speaking || listening.get()) {
            return
        }
        startBargeIn(generation)
    }

    private fun onSpeechFinish(generation: Int) {
        if (generation != speechGeneration.get()) {
            return
        }
        speaking = false
        if (!bargeInTriggered && bargeInListening.getAndSet(false)) {
            speechInput.stop()
        }
    }

    private fun startBargeIn(generation: Int) {
        if (!bargeInListening.compareAndSet(false, true)) {
            return
        }
        bargeInTriggered = false
        try {
            speechInput.startListening(
                onTranscript = { transcript -> onBargeInTranscript(generation, transcript) },
                onPartialTranscript = { transcript -> onBargeInPartial(generation, transcript) },
                onError = { onBargeInError(generation) },
            )
        } catch (_: Exception) {
            onBargeInError(generation)
        }
    }

    private fun onBargeInPartial(generation: Int, transcript: String) {
        if (!isCurrentBargeIn(generation) || !WakeWordDetector.containsWakeWord(transcript)) {
            return
        }
        stopTalking(generation)
    }

    private fun onBargeInTranscript(generation: Int, transcript: String) {
        if (generation != speechGeneration.get() ||
            !bargeInListening.compareAndSet(true, false)
        ) {
            return
        }
        val shouldHandle = bargeInTriggered || WakeWordDetector.containsWakeWord(transcript)
        bargeInTriggered = false
        if (shouldHandle) {
            if (speaking) {
                speaking = false
                speechOutput.stop()
            }
            onTranscript(transcript)
        } else if (speaking && generation == speechGeneration.get()) {
            startBargeIn(generation)
        }
    }

    private fun onBargeInError(generation: Int) {
        if (generation != speechGeneration.get()) {
            return
        }
        bargeInListening.set(false)
        bargeInTriggered = false
    }

    private fun stopTalking(generation: Int) {
        if (generation != speechGeneration.get()) {
            return
        }
        bargeInTriggered = true
        if (speaking) {
            speaking = false
            speechOutput.stop()
        }
    }

    private fun isCurrentBargeIn(generation: Int): Boolean =
        generation == speechGeneration.get() && bargeInListening.get()
}
