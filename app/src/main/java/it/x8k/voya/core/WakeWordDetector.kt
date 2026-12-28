package it.x8k.voya.core

sealed interface WakeWordResult {
    data class Command(val text: String) : WakeWordResult
    data object Missing : WakeWordResult
    data object Empty : WakeWordResult
}

object WakeWordDetector {
    const val WAKE_WORD = "computer"
    private val prefix = Regex(
        "^\\s*computer\\b[\\s,;:.-]*",
        RegexOption.IGNORE_CASE,
    )

    fun extract(transcript: String): WakeWordResult {
        if (!prefix.containsMatchIn(transcript)) {
            return WakeWordResult.Missing
        }
        val command = transcript.replaceFirst(prefix, "").trim()
        return if (command.isEmpty()) {
            WakeWordResult.Empty
        } else {
            WakeWordResult.Command(command)
        }
    }

    fun containsWakeWord(transcript: String): Boolean =
        TextNormalizer.normalize(transcript)
            .split(' ')
            .any { it == WAKE_WORD }
}
