package it.x8k.voya.core

sealed interface VoiceCommand {
    data class Assistant(val command: String) : VoiceCommand
    data object RequestCommand : VoiceCommand
}

class VoiceCommandPolicy {
    fun evaluate(transcript: String): VoiceCommand {
        if (transcript.isBlank()) {
            return VoiceCommand.RequestCommand
        }
        return when (val result = WakeWordDetector.extract(transcript)) {
            is WakeWordResult.Command -> VoiceCommand.Assistant(result.text)
            WakeWordResult.Empty -> VoiceCommand.RequestCommand
            WakeWordResult.Missing -> VoiceCommand.Assistant(transcript.trim())
        }
    }
}
