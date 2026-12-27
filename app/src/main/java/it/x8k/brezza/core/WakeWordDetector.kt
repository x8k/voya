package it.x8k.brezza.core

sealed interface WakeWordResult {
    data class Command(val text: String) : WakeWordResult
    data object Missing : WakeWordResult
    data object Empty : WakeWordResult
}

object WakeWordDetector {
    private val prefix = Regex("^\\s*compute\\b", RegexOption.IGNORE_CASE)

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
}
