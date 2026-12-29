package it.x8k.voya.core

object DirectiveIntentPolicy {
    private val phoneCandidate = Regex(
        "(?<![0-9+])\\+?[0-9][0-9\\s().-]{6,}[0-9](?![0-9])",
    )
    private val phoneIntent = Regex(
        "\\b(?:chiama|chiamare|chiamando|chiami|chiamo|telefona|telefonare|telefonando|" +
            "componi|compone|comporre|call|dial)\\b",
    )
    private val signalIntent = Regex(
        "\\b(?:apri|aprire|scrivi|scrivere|invia|inviare|contatta|contattare|" +
            "chiama|chiamare|call)\\b[^+]*\\bsignal\\b|" +
            "\\bsignal\\b[^+]*\\b(?:apri|aprire|scrivi|scrivere|invia|inviare|" +
            "contatta|contattare|chiama|chiamare|call)\\b",
    )
    private val negatedIntent = Regex(
        "\\bnon\\s+(?:[a-z0-9]+\\s+){0,3}" +
            "(?:chiama\\w*|telefona\\w*|telefonare|componi\\w*|call|dial|signal|" +
            "apri\\w*|scrivi\\w*|invia\\w*|contatta\\w*)\\b",
    )

    fun validatedDirective(
        command: String,
        directive: AssistantDirective,
    ): AssistantDirective? = when (directive) {
        is AssistantDirective.DialPhone -> validatedPhone(command, directive.number)
        is AssistantDirective.OpenSignalChat -> validatedSignal(command, directive.number)
        is AssistantDirective.Speak -> directive
    }

    private fun validatedPhone(command: String, number: String): AssistantDirective.DialPhone? {
        val normalized = TextNormalizer.normalize(command)
        if (!phoneIntent.containsMatchIn(normalized) ||
            normalized.split(' ').contains("signal") ||
            negatedIntent.containsMatchIn(normalized)
        ) {
            return null
        }
        val candidate = matchingNumber(command, number, requireInternational = false) ?: return null
        return AssistantDirective.DialPhone(candidate)
    }

    private fun validatedSignal(
        command: String,
        number: String,
    ): AssistantDirective.OpenSignalChat? {
        val normalized = TextNormalizer.normalize(command)
        if (!signalIntent.containsMatchIn(normalized) || negatedIntent.containsMatchIn(normalized)) {
            return null
        }
        val candidate = matchingNumber(command, number, requireInternational = true) ?: return null
        return AssistantDirective.OpenSignalChat(candidate)
    }

    private fun matchingNumber(
        command: String,
        number: String,
        requireInternational: Boolean,
    ): String? {
        val expected = PhoneNumber.parse(number)?.value ?: return null
        val expectedDigits = expected.digits()
        return extractNumbers(command).firstOrNull { candidate ->
            (!requireInternational || candidate.startsWith("+")) && candidate.digits() == expectedDigits
        }
    }

    private fun extractNumbers(command: String): Set<String> = buildSet {
        for (match in phoneCandidate.findAll(command)) {
            PhoneNumber.parse(match.value)?.let { add(it.value) }
        }
    }

    private fun String.digits(): String = filter { it in '0'..'9' }
}
