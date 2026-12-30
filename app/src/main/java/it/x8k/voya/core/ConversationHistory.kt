package it.x8k.voya.core

/** Memory-only, bounded history isolated by controller session and conversation mode. */
class ConversationHistory(
    capacity: Int = 20,
    private val maxCharsPerTurn: Int = DEFAULT_MAX_CHARS_PER_TURN,
    private val maxTotalChars: Int = DEFAULT_MAX_TOTAL_CHARS,
) {
    init {
        require(capacity >= 2) { "History capacity must hold one complete exchange" }
        require(maxCharsPerTurn > 0) { "Per-turn character budget must be positive" }
        require(maxTotalChars >= maxCharsPerTurn * 2L) {
            "Aggregate budget must hold one complete exchange"
        }
    }

    private val exchangeCapacity = capacity / 2
    private val lock = Any()
    private val turns = mutableMapOf<Key, MutableList<ConversationTurn>>()

    fun snapshot(token: CombadgeController.SessionToken, mode: ConversationMode): List<ConversationTurn> =
        synchronized(lock) {
            turns[Key(token, mode)]?.toList().orEmpty()
        }

    /** Appends and evicts complete pairs so every retained window preserves role ordering. */
    fun append(
        token: CombadgeController.SessionToken,
        mode: ConversationMode,
        user: ConversationTurn,
        assistant: ConversationTurn,
    ): Boolean {
        require(user.role == ConversationRole.USER) { "First turn must be the user query" }
        require(assistant.role == ConversationRole.ASSISTANT) { "Second turn must be the answer" }
        require(user.text.isNotBlank()) { "User query must not be blank" }
        require(assistant.text.isNotBlank()) { "Assistant answer must not be blank" }
        if (user.text.length > maxCharsPerTurn || assistant.text.length > maxCharsPerTurn) {
            return false
        }
        synchronized(lock) {
            val key = Key(token, mode)
            val updated = (turns[key].orEmpty() + listOf(user, assistant))
                .takeLast(exchangeCapacity * 2)
                .toMutableList()
            while (updated.size > 2 && updated.totalChars() > maxTotalChars) {
                updated.removeAt(0)
                updated.removeAt(0)
            }
            turns[key] = updated
        }
        return true
    }

    fun clear(token: CombadgeController.SessionToken) {
        synchronized(lock) {
            turns.keys.removeAll { it.token == token }
        }
    }

    private fun List<ConversationTurn>.totalChars(): Long =
        sumOf { it.text.length.toLong() }

    private data class Key(
        val token: CombadgeController.SessionToken,
        val mode: ConversationMode,
    )

    private companion object {
        const val DEFAULT_MAX_CHARS_PER_TURN = 4_000
        const val DEFAULT_MAX_TOTAL_CHARS = 16_000
    }
}
