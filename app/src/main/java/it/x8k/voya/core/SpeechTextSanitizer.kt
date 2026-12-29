package it.x8k.voya.core

data class SanitizedSpeechText(
    val text: String,
    val contentComplete: Boolean,
)

internal class SpeechProcessingCancelled : RuntimeException()

internal fun checkSpeechProcessingFence(fence: () -> Boolean) {
    if (!fence()) throw SpeechProcessingCancelled()
}

object SpeechTextSanitizer {
    const val MAX_SPOKEN_CHARS = 280
    private const val MAX_CLEANUP_PASSES = 128
    private const val MAX_CLEANUP_WORK_CHARS = 100_000L
    private const val FENCE_CHECK_INTERVAL = 4_096

    private val keycap = Regex("[#*0-9]\\uFE0F?\\u20E3")
    private val bareUrl = Regex("(?i)\\b(?:https?://|www\\.)\\S+")
    private val escapedMarkdown = Regex("\\\\([\\\\`*{}\\[\\]()#+\\-.!_>])")
    private val codeFence = Regex("```[a-zA-Z0-9_-]*")
    private val heading = Regex("(?m)^[ \\t]{0,3}#{1,6}[ \\t]+")
    private val bullet = Regex("(?m)^[ \\t]*[-+*][ \\t]+")
    private val numberedBullet = Regex("(?m)^[ \\t]*\\d{1,3}[.)][ \\t]+")
    private val blockquote = Regex("(?m)^[ \\t]*>[ \\t]?")
    private val markdownCharacters = Regex("[`*_~|]")
    private val emoticons = Regex(
        "(?i)(?<![\\p{L}\\p{N}])(?::|;|=|8|>)-?['\"]?(?:\\)|\\(|\\[|\\]|D|P|O|X|/|\\*|\\\\)['\"]?" +
            "(?![\\p{L}\\p{N}])|<3|(?<![\\p{L}\\p{N}])\\^[_-]\\^(?![\\p{L}\\p{N}])" +
            "|(?<![\\p{L}\\p{N}])[O0][-_][O0](?![\\p{L}\\p{N}])",
    )
    private val whitespace = Regex("\\s+")
    private val spaceBeforePunctuation = Regex("\\s+([,.;:!?])")
    private val duplicateSentenceEnd = Regex("([.!?])\\s*[.!?]+")
    private val sentenceEnd = Regex("[.!?]+(?=\\s|$)")

    fun sanitize(text: String): String = shorten(limitSentences(sanitizeFull(text)))

    fun sanitizeFull(text: String): String = sanitizeFullDetailed(text).text

    /**
     * Cleans newly exposed patterns within deterministic pass/work bounds. The final stability
     * check preserves converged punctuation; exhausted bounds are explicitly marked incomplete.
     */
    fun sanitizeFullDetailed(
        text: String,
        fence: () -> Boolean = { true },
    ): SanitizedSpeechText {
        checkSpeechProcessingFence(fence)
        var current = text
        var passes = 0
        var workChars = 0L
        while (passes < MAX_CLEANUP_PASSES && workChars < MAX_CLEANUP_WORK_CHARS) {
            checkSpeechProcessingFence(fence)
            val next = sanitizeFullOnce(current, fence)
            passes += 1
            workChars += current.length.toLong()
            if (next == current) return SanitizedSpeechText(current, contentComplete = true)
            current = next
        }
        val stable = sanitizeFullOnce(current, fence)
        if (stable == current) return SanitizedSpeechText(current, contentComplete = true)
        return SanitizedSpeechText(sanitizeLinearFallback(stable, fence), contentComplete = false)
    }

    private fun sanitizeLinearFallback(
        text: String,
        fence: () -> Boolean,
    ): String {
        checkSpeechProcessingFence(fence)
        val content = text.split(whitespace)
            .filterNot { token ->
                checkSpeechProcessingFence(fence)
                token.isEmpty() || token.contains("http", ignoreCase = true) ||
                    token.contains("www", ignoreCase = true)
            }
            .mapNotNull { token ->
                checkSpeechProcessingFence(fence)
                token.filter { it.isLetterOrDigit() }.ifEmpty { null }
            }
            .joinToString(" ")
        checkSpeechProcessingFence(fence)
        return whitespace.replace(emoticons.replace(content, " "), " ").trim()
    }

    private fun sanitizeFullOnce(
        text: String,
        fence: () -> Boolean,
    ): String {
        checkSpeechProcessingFence(fence)
        var result = text.replace("\r\n", "\n").replace('\r', '\n')
        result = keycap.replace(result, " ")
        checkSpeechProcessingFence(fence)
        result = replaceMarkdown(result, image = true, fence = fence)
        result = replaceMarkdown(result, image = false, fence = fence)
        result = bareUrl.replace(result, " ")
        checkSpeechProcessingFence(fence)
        result = replaceHtmlTags(result, fence)
        result = escapedMarkdown.replace(result, "$1")
        result = codeFence.replace(result, " ")
        checkSpeechProcessingFence(fence)
        result = heading.replace(result, "")
        result = bullet.replace(result, "")
        result = numberedBullet.replace(result, "")
        result = blockquote.replace(result, "")
        checkSpeechProcessingFence(fence)
        result = emoticons.replace(result, " ")
        result = markdownCharacters.replace(result, " ")
        result = removeEmoji(result, fence)
        result = result.replace(Regex("\\n+"), ". ")
        checkSpeechProcessingFence(fence)
        result = whitespace.replace(result, " ")
        result = spaceBeforePunctuation.replace(result, "$1")
        result = duplicateSentenceEnd.replace(result, "$1")
        checkSpeechProcessingFence(fence)
        return result.trim()
    }

    /** Leftmost Markdown replacement with O(1) delimiter lookup instead of regex backtracking. */
    private fun replaceMarkdown(
        text: String,
        image: Boolean,
        fence: () -> Boolean,
    ): String {
        checkSpeechProcessingFence(fence)
        if (image && !text.contains("![") || !image && !text.contains('[')) {
            return text
        }
        val nextBracket = nextDelimiter(text, ']', fence)
        val nextParenthesis = nextDelimiter(text, ')', fence)
        val output = StringBuilder(text.length)
        var index = 0
        var copiedUntil = 0
        var replaced = false
        while (index < text.length) {
            if (index % FENCE_CHECK_INTERVAL == 0) checkSpeechProcessingFence(fence)
            val opener = if (image) index + 1 else index
            val hasOpener = if (image) {
                text[index] == '!' && opener < text.length && text[opener] == '['
            } else {
                text[index] == '['
            }
            if (hasOpener) {
                val captionStart = opener + 1
                val closeBracket = nextBracket[captionStart]
                if (closeBracket >= 0 && closeBracket + 1 < text.length &&
                    text[closeBracket + 1] == '('
                ) {
                    val closeParenthesis = nextParenthesis[closeBracket + 2]
                    if (closeParenthesis >= 0) {
                        output.append(text, copiedUntil, index)
                        output.append(text, captionStart, closeBracket)
                        index = closeParenthesis + 1
                        copiedUntil = index
                        replaced = true
                        continue
                    }
                }
            }
            index += 1
        }
        if (!replaced) return text
        output.append(text, copiedUntil, text.length)
        return output.toString()
    }

    /** Matches `<[^>]+>` left to right without rescanning unmatched delimiters. */
    private fun replaceHtmlTags(
        text: String,
        fence: () -> Boolean,
    ): String {
        checkSpeechProcessingFence(fence)
        if (!text.contains('<')) return text
        val nextBracket = nextDelimiter(text, '>', fence)
        val output = StringBuilder(text.length)
        var index = 0
        var copiedUntil = 0
        var replaced = false
        while (index < text.length) {
            if (index % FENCE_CHECK_INTERVAL == 0) checkSpeechProcessingFence(fence)
            if (text[index] == '<') {
                val closeBracket = nextBracket[index + 1]
                if (closeBracket > index + 1) {
                    output.append(text, copiedUntil, index)
                    output.append(' ')
                    index = closeBracket + 1
                    copiedUntil = index
                    replaced = true
                    checkSpeechProcessingFence(fence)
                    continue
                }
            }
            index += 1
        }
        if (!replaced) return text
        output.append(text, copiedUntil, text.length)
        return output.toString()
    }

    private fun nextDelimiter(
        text: String,
        delimiter: Char,
        fence: () -> Boolean,
    ): IntArray {
        val next = IntArray(text.length + 1) { -1 }
        var found = -1
        for (index in text.length - 1 downTo 0) {
            if (index % FENCE_CHECK_INTERVAL == 0) checkSpeechProcessingFence(fence)
            if (text[index] == delimiter) found = index
            next[index] = found
        }
        return next
    }

    private fun limitSentences(value: String): String {
        val endings = sentenceEnd.findAll(value).take(3).toList()
        if (endings.size <= 2) {
            return value
        }
        return value.substring(0, endings[1].range.last + 1).trim()
    }

    private fun removeEmoji(
        value: String,
        fence: () -> Boolean,
    ): String = buildString {
        var index = 0
        while (index < value.length) {
            if (index % FENCE_CHECK_INTERVAL == 0) checkSpeechProcessingFence(fence)
            val codePoint = value.codePointAt(index)
            if (!isEmoji(codePoint)) {
                appendCodePoint(codePoint)
            }
            index += Character.charCount(codePoint)
        }
    }

    private fun isEmoji(codePoint: Int): Boolean =
        codePoint == 0x200D ||
            codePoint == 0x20E3 ||
            codePoint == 0xFE0E ||
            codePoint == 0xFE0F ||
            codePoint == 0x203C ||
            codePoint == 0x2049 ||
            codePoint == 0x2122 ||
            codePoint == 0x2139 ||
            codePoint == 0x3030 ||
            codePoint == 0x303D ||
            codePoint == 0x3297 ||
            codePoint == 0x3299 ||
            codePoint in 0x2190..0x21FF ||
            codePoint in 0x2300..0x23FF ||
            codePoint in 0x2600..0x27BF ||
            codePoint in 0x2B00..0x2BFF ||
            codePoint in 0x1F000..0x1FAFF ||
            codePoint in 0x1FC00..0x1FFFD ||
            codePoint in 0xE0100..0xE01EF

    private fun shorten(value: String): String {
        if (value.length <= MAX_SPOKEN_CHARS) {
            return value
        }
        val cut = value.take(MAX_SPOKEN_CHARS - 1)
        val lastSpace = cut.lastIndexOf(' ')
        val end = if (lastSpace >= MAX_SPOKEN_CHARS / 2) lastSpace else cut.length
        return cut.take(end).trimEnd(' ', ',', ';', ':', '.', '!', '?') + "."
    }
}
