package it.x8k.brezza.core

class DemoAssistantGateway : AssistantGateway {
    override fun interpret(command: String, context: AssistantContext): AssistantDirective {
        val normalized = TextNormalizer.normalize(command)
        if (normalized.contains("leggi")) {
            return if (context.hasPendingNotification) {
                AssistantDirective.ReadLatestNotification
            } else {
                AssistantDirective.Speak("Non c'è una nuova notifica da leggere.")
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
            AssistantDirective.OpenSignalChat(phoneNumber.value)
        } else {
            AssistantDirective.DialPhone(phoneNumber.value)
        }
    }

    private companion object {
        val phoneCandidate = Regex("\\+?\\d[\\d\\s().-]{7,}")
    }
}
