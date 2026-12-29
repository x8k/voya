package it.x8k.voya.core

data class MistralSettings(
    val endpoint: String = DEFAULT_ENDPOINT,
    val modelId: String = DEFAULT_MODEL_ID,
    val websearchAgentId: String = "",
) {
    companion object {
        const val DEFAULT_ENDPOINT = "https://api.mistral.ai/v1/chat/completions"
        const val DEFAULT_MODEL_ID = "ministral-3b-latest"
        const val MAX_WEBSEARCH_AGENT_ID_LENGTH = 200

        fun normalizeWebsearchAgentId(raw: String): String {
            val normalized = raw.trim()
            if (normalized.length > MAX_WEBSEARCH_AGENT_ID_LENGTH) {
                throw AssistantException(
                    "Invalid Mistral websearch agent ID",
                    "L'ID dell'agent di ricerca deve contenere al massimo 200 caratteri.",
                )
            }
            return normalized
        }
    }
}

interface MistralSettingsStore {
    fun load(): MistralSettings
    fun save(settings: MistralSettings)
}
