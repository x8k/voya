package it.x8k.brezza.platform

import it.x8k.brezza.core.AssistantDirective
import it.x8k.brezza.core.CallChannel
import it.x8k.brezza.core.CallRequest
import it.x8k.brezza.core.CallRequestNotifier
import it.x8k.brezza.core.DirectiveHandler
import it.x8k.brezza.core.NotificationSpeechFormatter
import it.x8k.brezza.core.PendingNotificationStore
import it.x8k.brezza.core.ReadLatestNotificationUseCase
import it.x8k.brezza.core.SpeechOutput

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
            is AssistantDirective.OpenSignalChat -> callRequestNotifier.notify(
                CallRequest(CallChannel.SIGNAL, directive.number),
            )
            is AssistantDirective.Speak -> speechOutput.speak(directive.text)
        }
    }
}
