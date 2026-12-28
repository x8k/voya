package it.x8k.voya.core

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

class CombadgeController(
    private val speechInput: SpeechInput,
    private val gatewayProvider: AssistantGatewayProvider,
    private val directiveHandler: DirectiveHandler,
    private val speechOutput: SpeechOutput,
    private val store: PendingNotificationStore,
    private val notificationWindow: NotificationInteractionWindow,
    private val policy: VoiceCommandPolicy = VoiceCommandPolicy(),
    private val ioExecutor: Executor,
    private val callbackExecutor: Executor,
) {
    private val listening = AtomicBoolean(false)
    private val notificationReadAllowed = AtomicBoolean(false)

    fun captureNotificationInteraction(): Boolean = notificationWindow.consume()

    fun onCombadgePressed() {
        onCombadgePressed(captureNotificationInteraction())
    }

    fun onCombadgePressed(allowNotificationRead: Boolean) {
        if (!listening.compareAndSet(false, true)) {
            return
        }
        notificationReadAllowed.set(allowNotificationRead && store.hasUnread())
        speechInput.startListening(
            onTranscript = { transcript ->
                listening.set(false)
                onTranscript(transcript)
            },
            onError = {
                listening.set(false)
                notificationReadAllowed.set(false)
                speak("Non ho capito. Riprova.")
            },
        )
    }

    fun onTranscript(transcript: String) {
        val allowNotificationRead = notificationReadAllowed.getAndSet(false)
        when (val command = policy.evaluate(transcript)) {
            is VoiceCommand.Assistant -> interpret(command.command, allowNotificationRead)
            VoiceCommand.RequestCommand -> speak("Dimmi il comando.")
        }
    }

    fun stop() {
        listening.set(false)
        notificationReadAllowed.set(false)
        speechInput.stop()
    }

    private fun interpret(command: String, allowNotificationRead: Boolean) {
        ioExecutor.execute {
            try {
                val canReadNotification = allowNotificationRead && store.hasUnread()
                val directive = gatewayProvider.get().interpret(
                    command,
                    AssistantContext(
                        hasPendingNotification = store.hasUnread(),
                        allowNotificationRead = canReadNotification,
                    ),
                )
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
                speak(error.userMessage ?: "Il servizio Mistral non è raggiungibile.")
            }
        }
    }

    private fun dispatch(directive: AssistantDirective) {
        callbackExecutor.execute {
            directiveHandler.handle(directive)
        }
    }

    private fun speak(text: String) {
        callbackExecutor.execute {
            speechOutput.speak(text)
        }
    }
}
