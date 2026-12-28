package it.x8k.brezza.core

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

class CombadgeController(
    private val speechInput: SpeechInput,
    private val gatewayProvider: AssistantGatewayProvider,
    private val directiveHandler: DirectiveHandler,
    private val speechOutput: SpeechOutput,
    private val store: PendingNotificationStore,
    private val policy: VoiceCommandPolicy = VoiceCommandPolicy(),
    private val ioExecutor: Executor,
    private val callbackExecutor: Executor,
) {
    private val listening = AtomicBoolean(false)

    fun onCombadgePressed() {
        if (!listening.compareAndSet(false, true)) {
            return
        }
        speechInput.startListening(
            onTranscript = { transcript ->
                listening.set(false)
                onTranscript(transcript)
            },
            onError = {
                listening.set(false)
                speak("Non ho capito. Riprova.")
            },
        )
    }

    fun onTranscript(transcript: String) {
        when (val command = policy.evaluate(transcript, store.hasUnread())) {
            is VoiceCommand.Assistant -> interpret(command.command)
            VoiceCommand.ReadLatestNotification -> dispatch(AssistantDirective.ReadLatestNotification)
            VoiceCommand.RequestCommand -> speak("Dimmi il comando dopo Compute.")
            VoiceCommand.RequestWakeWord -> speak("Per iniziare, dì Compute seguito dal comando.")
        }
    }

    fun stop() {
        listening.set(false)
        speechInput.stop()
    }

    private fun interpret(command: String) {
        ioExecutor.execute {
            try {
                val directive = gatewayProvider.get().interpret(
                    command,
                    AssistantContext(hasPendingNotification = store.hasUnread()),
                )
                dispatch(directive)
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
