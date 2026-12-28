package it.x8k.voya.platform

import it.x8k.voya.core.AssistantDirective
import it.x8k.voya.core.CallChannel
import it.x8k.voya.core.CallRequest
import it.x8k.voya.core.CallRequestNotifier
import it.x8k.voya.core.DirectiveHandler
import it.x8k.voya.core.NotificationSpeechFormatter
import it.x8k.voya.core.PendingNotificationStore
import it.x8k.voya.core.ReadLatestNotificationUseCase
import it.x8k.voya.core.SignalLinkBuilder
import it.x8k.voya.core.SpeechOutput

class AppDirectiveHandler(
    store: PendingNotificationStore,
    private val speechOutput: SpeechOutput,
    private val callRequestNotifier: CallRequestNotifier,
) : DirectiveHandler {
    private val readLatest = ReadLatestNotificationUseCase(store)
    private val formatter = NotificationSpeechFormatter()

    override fun handle(directive: AssistantDirective) {
        when (directive) {
            AssistantDirective.ReadLatestNotification -> {
                val notification = readLatest.execute()
                speechOutput.speak(
                    notification?.let(formatter::format) ?: "Non ci sono notifiche da leggere.",
                )
            }
            is AssistantDirective.DialPhone -> callRequestNotifier.notify(
                CallRequest(CallChannel.PHONE, directive.number),
            )
            is AssistantDirective.OpenSignalChat -> {
                if (directive.number.startsWith("+")) {
                    callRequestNotifier.notify(
                        CallRequest(CallChannel.SIGNAL, directive.number),
                    )
                } else {
                    speechOutput.speak(SignalLinkBuilder.INTERNATIONAL_NUMBER_MESSAGE)
                }
            }
            is AssistantDirective.Speak -> speechOutput.speak(directive.text)
        }
    }
}
