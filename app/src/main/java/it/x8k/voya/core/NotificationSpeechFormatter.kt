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
                    listOf(notification.appLabel, notification.title),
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
        listOf(notification.appLabel, notification.title, notification.text),
        fence,
    )

    private fun chunks(
        fields: List<String>,
        fence: () -> Boolean,
    ): FormattedNotificationSpeech {
        checkSpeechProcessingFence(fence)
        val sanitizedFields = mutableListOf<String>()
        for (field in fields.filter(String::isNotBlank).distinct()) {
            if (!field.hasValidSurrogatePairs(fence)) {
                return FormattedNotificationSpeech(emptyList(), contentComplete = false)
            }
            val sanitized = SpeechTextSanitizer.sanitizeFullDetailed(field, fence)
            if (!sanitized.contentComplete || !sanitized.text.hasValidSurrogatePairs(fence)) {
                return FormattedNotificationSpeech(emptyList(), contentComplete = false)
            }
            sanitizedFields += sanitized.text
        }
        val sanitizedText = sanitizedFields.joinToString(". ").trim()
        if (sanitizedText.isEmpty() ||
            !sanitizedText.hasValidSurrogatePairs(fence) ||
            !sanitizedText.hasSpeakableContent(fence)
        ) {
            return FormattedNotificationSpeech(emptyList(), contentComplete = false)
        }
        val pieces = sanitizedText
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
                    var end = start + MAX_UTTERANCE_CHARS
                    if (Character.isHighSurrogate(word[end - 1])) {
                        end -= 1
                    }
                    result += word.substring(start, end)
                    start = end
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

    private fun String.hasValidSurrogatePairs(fence: () -> Boolean): Boolean {
        var index = 0
        while (index < length) {
            if (index % FENCE_CHECK_INTERVAL == 0) {
                checkSpeechProcessingFence(fence)
            }
            when {
                Character.isHighSurrogate(this[index]) -> {
                    if (index + 1 >= length || !Character.isLowSurrogate(this[index + 1])) {
                        return false
                    }
                    index += 2
                }
                Character.isLowSurrogate(this[index]) -> return false
                else -> index += 1
            }
        }
        return true
    }

    private fun String.hasSpeakableContent(fence: () -> Boolean): Boolean {
        var index = 0
        while (index < length) {
            if (index % FENCE_CHECK_INTERVAL == 0) {
                checkSpeechProcessingFence(fence)
            }
            val codePoint = codePointAt(index)
            val type = Character.getType(codePoint)
            if (Character.isLetterOrDigit(codePoint) ||
                type == Character.LETTER_NUMBER.toInt() ||
                type == Character.OTHER_NUMBER.toInt()
            ) {
                return true
            }
            index += Character.charCount(codePoint)
        }
        return false
    }

    private companion object {
        const val FENCE_CHECK_INTERVAL = 4_096
        const val MAX_SUMMARIES = 3
        const val MAX_SENTENCES_PER_UTTERANCE = 2
        const val MAX_UTTERANCE_CHARS = SpeechTextSanitizer.MAX_SPOKEN_CHARS - 1
    }
}
