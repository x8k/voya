package it.x8k.voya.core

data class FormattedNotificationSpeech(
    val utterances: List<String>,
    val contentComplete: Boolean = true,
)

class NotificationSpeechFormatter {
    fun summaries(
        notifications: List<StoredNotification>,
        fence: () -> Boolean = { true },
    ): FormattedNotificationSpeech {
        val result = mutableListOf<String>()
        notifications
            .sortedByDescending(StoredNotification::version)
            .take(MAX_SUMMARIES)
            .forEach { stored ->
                checkSpeechProcessingFence(fence)
                val notification = stored.notification
                val formatted = chunks(
                    listOf(notification.appLabel, notification.title)
                        .filter(String::isNotBlank)
                        .distinct()
                        .joinToString(". "),
                    fence,
                )
                if (!formatted.contentComplete) {
                    return FormattedNotificationSpeech(emptyList(), contentComplete = false)
                }
                result += formatted.utterances
            }
        return FormattedNotificationSpeech(result)
    }

    fun content(
        notification: IncomingNotification,
        fence: () -> Boolean = { true },
    ): FormattedNotificationSpeech = chunks(
        listOf(notification.appLabel, notification.title, notification.text)
            .filter(String::isNotBlank)
            .distinct()
            .joinToString(". "),
        fence,
    )

    private fun chunks(
        rawText: String,
        fence: () -> Boolean,
    ): FormattedNotificationSpeech {
        checkSpeechProcessingFence(fence)
        val sanitized = SpeechTextSanitizer.sanitizeFullDetailed(rawText, fence)
        if (!sanitized.contentComplete) {
            return FormattedNotificationSpeech(emptyList(), contentComplete = false)
        }
        if (sanitized.text.isEmpty()) {
            return FormattedNotificationSpeech(emptyList())
        }
        val pieces = sanitized.text
            .split(Regex("(?<=[.!?])\\s+"))
            .filter(String::isNotBlank)
            .flatMap { piece -> splitLongPiece(piece, fence) }
        val result = mutableListOf<String>()
        var current = mutableListOf<String>()
        var currentLength = 0
        pieces.forEach { piece ->
            checkSpeechProcessingFence(fence)
            if (current.isNotEmpty() &&
                (current.size == MAX_SENTENCES_PER_UTTERANCE ||
                    currentLength + 1 + piece.length > MAX_UTTERANCE_CHARS)
            ) {
                result += current.joinToString(" ")
                current = mutableListOf()
                currentLength = 0
            }
            current += piece
            currentLength += piece.length + if (current.size == 1) 0 else 1
        }
        if (current.isNotEmpty()) {
            result += current.joinToString(" ")
        }
        return FormattedNotificationSpeech(result)
    }

    private fun splitLongPiece(
        piece: String,
        fence: () -> Boolean,
    ): List<String> {
        checkSpeechProcessingFence(fence)
        if (piece.length <= MAX_UTTERANCE_CHARS) {
            return listOf(piece)
        }
        val result = mutableListOf<String>()
        var current = ""
        piece.split(Regex("\\s+")).filter(String::isNotBlank).forEach { word ->
            checkSpeechProcessingFence(fence)
            if (word.length > MAX_UTTERANCE_CHARS) {
                if (current.isNotEmpty()) {
                    result += current
                    current = ""
                }
                var start = 0
                while (word.length - start > MAX_UTTERANCE_CHARS) {
                    checkSpeechProcessingFence(fence)
                    result += word.substring(start, start + MAX_UTTERANCE_CHARS)
                    start += MAX_UTTERANCE_CHARS
                }
                current = word.substring(start)
            } else if (current.isEmpty()) {
                current = word
            } else if (current.length + 1 + word.length <= MAX_UTTERANCE_CHARS) {
                current += " $word"
            } else {
                result += current
                current = word
            }
        }
        if (current.isNotEmpty()) {
            result += current
        }
        return result
    }

    private companion object {
        const val MAX_SUMMARIES = 3
        const val MAX_SENTENCES_PER_UTTERANCE = 2
        const val MAX_UTTERANCE_CHARS = SpeechTextSanitizer.MAX_SPOKEN_CHARS - 1
    }
}
