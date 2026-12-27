package it.x8k.brezza.core

sealed interface VoiceCommand {
    data class Assistant(val command: String) : VoiceCommand
    data object ReadLatestNotification : VoiceCommand
    data object RequestWakeWord : VoiceCommand
    data object RequestCommand : VoiceCommand
}

class VoiceCommandPolicy {
    fun evaluate(transcript: String, hasUnreadNotification: Boolean): VoiceCommand {
        val normalized = TextNormalizer.normalize(transcript)
        if (hasUnreadNotification && normalized in readPhrases) {
            return VoiceCommand.ReadLatestNotification
        }
        return when (val result = WakeWordDetector.extract(transcript)) {
            is WakeWordResult.Command -> VoiceCommand.Assistant(result.text)
            WakeWordResult.Empty -> VoiceCommand.RequestCommand
            WakeWordResult.Missing -> VoiceCommand.RequestWakeWord
        }
    }

    private companion object {
        val readPhrases = setOf(
            "leggi",
            "leggi la notifica",
            "leggi l ultima notifica",
            "leggi ultima notifica",
        )
    }
}
