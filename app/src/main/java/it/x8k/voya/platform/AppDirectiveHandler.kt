package it.x8k.voya.platform

import it.x8k.voya.core.AssistantDirective
import it.x8k.voya.core.CallChannel
import it.x8k.voya.core.CallRequest
import it.x8k.voya.core.CallRequestNotifier
import it.x8k.voya.core.DirectiveCompletion
import it.x8k.voya.core.DirectiveHandler
import it.x8k.voya.core.SignalLinkBuilder
import it.x8k.voya.core.SpeechOutput

class AppDirectiveHandler(
    private val speechOutput: SpeechOutput,
    private val callRequestNotifier: CallRequestNotifier,
) : DirectiveHandler {
    override fun handle(directive: AssistantDirective) {
        handleWithCompletion(directive)
    }

    override fun handleWithCompletion(directive: AssistantDirective): DirectiveCompletion {
        when (directive) {
            is AssistantDirective.DialPhone -> {
                callRequestNotifier.notify(
                    CallRequest(CallChannel.PHONE, directive.number),
                )
                return DirectiveCompletion.ConfirmationPosted(PHONE_CONFIRMATION_FEEDBACK)
            }
            is AssistantDirective.OpenSignalChat -> {
                if (directive.number.startsWith("+")) {
                    callRequestNotifier.notify(
                        CallRequest(CallChannel.SIGNAL, directive.number),
                    )
                    return DirectiveCompletion.ConfirmationPosted(SIGNAL_CONFIRMATION_FEEDBACK)
                }
                speechOutput.speak(SignalLinkBuilder.INTERNATIONAL_NUMBER_MESSAGE)
            }
            is AssistantDirective.Speak -> speechOutput.speak(directive.text)
        }
        return DirectiveCompletion.None
    }

    companion object {
        const val PHONE_CONFIRMATION_FEEDBACK =
            "Controlla la notifica per confermare il dialer."
        const val SIGNAL_CONFIRMATION_FEEDBACK =
            "Controlla la notifica per confermare la chat Signal."
    }
}
