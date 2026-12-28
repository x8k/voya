package it.x8k.voya.core

object SpeechTextSanitizer {
    const val MAX_SPOKEN_CHARS = 280

    private val keycap = Regex("[#*0-9]\\uFE0F?\\u20E3")
    private val markdownImage = Regex("!\\[([^]]*)]\\([^)]*\\)")
    private val markdownLink = Regex("\\[([^]]*)]\\([^)]*\\)")
    private val bareUrl = Regex("(?i)\\b(?:https?://|www\\.)\\S+")
    private val htmlTag = Regex("<[^>]+>")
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

    fun sanitize(text: String): String {
        var result = text.replace("\r\n", "\n").replace('\r', '\n')
        result = keycap.replace(result, " ")
        result = markdownImage.replace(result, "$1")
        result = markdownLink.replace(result, "$1")
        result = bareUrl.replace(result, " ")
        result = htmlTag.replace(result, " ")
        result = escapedMarkdown.replace(result, "$1")
        result = codeFence.replace(result, " ")
        result = heading.replace(result, "")
        result = bullet.replace(result, "")
        result = numberedBullet.replace(result, "")
        result = blockquote.replace(result, "")
        result = markdownCharacters.replace(result, " ")
        result = emoticons.replace(result, " ")
        result = removeEmoji(result)
        result = result.replace(Regex("\\n+"), ". ")
        result = whitespace.replace(result, " ")
        result = spaceBeforePunctuation.replace(result, "$1")
        result = duplicateSentenceEnd.replace(result, "$1")
        return shorten(limitSentences(result.trim()))
    }

    private fun limitSentences(value: String): String {
        val endings = sentenceEnd.findAll(value).take(3).toList()
        if (endings.size <= 2) {
            return value
        }
        return value.substring(0, endings[1].range.last + 1).trim()
    }

    private fun removeEmoji(value: String): String = buildString {
        var index = 0
        while (index < value.length) {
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
