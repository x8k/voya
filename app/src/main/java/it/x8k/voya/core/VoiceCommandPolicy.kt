package it.x8k.voya.core

sealed interface VoiceCommand {
    data class Assistant(val command: String) : VoiceCommand
    data class Search(val query: String) : VoiceCommand
    data object RequestCommand : VoiceCommand
    data object ReadActiveNotifications : VoiceCommand
    data class ReadNotification(val query: String) : VoiceCommand
    data object InvalidNotification : VoiceCommand
}

class VoiceCommandPolicy {
    fun evaluate(transcript: String): VoiceCommand {
        if (transcript.isBlank()) {
            return VoiceCommand.RequestCommand
        }
        val command = when (val result = WakeWordDetector.extract(transcript)) {
            is WakeWordResult.Command -> result.text
            WakeWordResult.Empty -> return VoiceCommand.RequestCommand
            WakeWordResult.Missing -> transcript.trim()
        }
        return searchCommand(command)
            ?: localNotificationCommand(command)
            ?: VoiceCommand.Assistant(command)
    }

    private fun searchCommand(command: String): VoiceCommand? {
        val trimmed = command.trim()
        val match = SEARCH_PREFIX.find(trimmed) ?: return null
        val queryStart = match.range.last + 1
        if (queryStart < trimmed.length &&
            (trimmed[queryStart].isLetterOrDigit() || trimmed[queryStart] == '_')
        ) {
            return null
        }
        val query = trimmed.substring(queryStart)
            .trimStart { it.isWhitespace() || it == ':' || it == ',' || it == ';' }
            .trim()
        return if (query.any { it.isLetterOrDigit() }) {
            VoiceCommand.Search(query)
        } else {
            VoiceCommand.RequestCommand
        }
    }

    private fun localNotificationCommand(command: String): VoiceCommand? {
        val normalized = TextNormalizer.normalize(command)
        if (!normalized.contains("notific")) {
            return null
        }
        if (LIST_ACTIVE.matches(normalized)) {
            return VoiceCommand.ReadActiveNotifications
        }
        val singular = READ_SINGULAR.matchEntire(normalized)
        if (singular != null) {
            return readQuery(singular.groupValues[1])
        }
        val plural = READ_PLURAL.matchEntire(normalized)
        if (plural != null) {
            return readQuery(plural.groupValues[1])
        }
        return VoiceCommand.InvalidNotification
    }

    private fun readQuery(rawQuery: String): VoiceCommand {
        val query = rawQuery.replaceFirst(QUERY_PREFIX, "").trim()
        return if (query.isEmpty()) {
            VoiceCommand.InvalidNotification
        } else {
            VoiceCommand.ReadNotification(query)
        }
    }

    private companion object {
        val SEARCH_PREFIX = Regex("^(?:cerca|search)", RegexOption.IGNORE_CASE)
        val LIST_ACTIVE = Regex("^(?:leggi|leggimi)\\s+le\\s+notifiche\\s+attive$")
        val READ_SINGULAR = Regex("^(?:leggi|leggimi)\\s+la\\s+notifica(?:\\s+(.*))?$")
        val READ_PLURAL = Regex("^(?:leggi|leggimi)\\s+le\\s+notifiche\\s+(.+)$")
        val QUERY_PREFIX = Regex("^(?:(?:di|del|dello|della|dei|degli|delle|dell)\\s+)+")
    }
}
