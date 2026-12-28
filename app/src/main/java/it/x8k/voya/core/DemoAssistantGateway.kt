package it.x8k.voya.core

class DemoAssistantGateway : AssistantGateway {
    override fun interpret(command: String, context: AssistantContext): AssistantDirective {
        val normalized = TextNormalizer.normalize(command)
        if (normalized.contains("leggi")) {
            return if (context.hasPendingNotification && context.allowNotificationRead) {
                AssistantDirective.ReadLatestNotification
            } else {
                AssistantDirective.Speak("Non c'è una notifica leggibile in questa sessione.")
            }
        }
        val callRequested = normalized.contains("chiama") || normalized.contains("telefona")
        if (!callRequested) {
            return AssistantDirective.Speak("Non ho capito il comando.")
        }
        val candidate = phoneCandidate.find(command)?.value
            ?: return AssistantDirective.Speak("Dimmi il numero di telefono.")
        val phoneNumber = PhoneNumber.parse(candidate)
            ?: return AssistantDirective.Speak("Il numero di telefono non è valido.")
        return if (normalized.contains("signal")) {
            if (phoneNumber.value.startsWith("+")) {
                AssistantDirective.OpenSignalChat(phoneNumber.value)
            } else {
                AssistantDirective.Speak(SignalLinkBuilder.INTERNATIONAL_NUMBER_MESSAGE)
            }
        } else {
            AssistantDirective.DialPhone(phoneNumber.value)
        }
    }

    private companion object {
        val phoneCandidate = Regex("\\+?\\d[\\d\\s().-]{7,}")
    }
}
