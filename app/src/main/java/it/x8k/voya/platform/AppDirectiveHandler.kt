package it.x8k.voya.platform

import it.x8k.voya.core.AssistantDirective
import it.x8k.voya.core.CallChannel
import it.x8k.voya.core.CallRequest
import it.x8k.voya.core.CallRequestNotifier
import it.x8k.voya.core.DirectiveHandler
import it.x8k.voya.core.SignalLinkBuilder
import it.x8k.voya.core.SpeechOutput

class AppDirectiveHandler(
    private val speechOutput: SpeechOutput,
    private val callRequestNotifier: CallRequestNotifier,
) : DirectiveHandler {
    override fun handle(directive: AssistantDirective) {
        when (directive) {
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
