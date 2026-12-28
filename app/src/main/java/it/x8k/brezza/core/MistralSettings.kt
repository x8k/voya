package it.x8k.brezza.core

data class MistralSettings(
    val endpoint: String = DEFAULT_ENDPOINT,
    val modelId: String = DEFAULT_MODEL_ID,
    val demoMode: Boolean = false,
) {
    companion object {
        const val DEFAULT_ENDPOINT = "https://api.mistral.ai/v1/chat/completions"
        const val DEFAULT_MODEL_ID = "ministral-3b-latest"
    }
}

interface MistralSettingsStore {
    fun load(): MistralSettings
    fun save(settings: MistralSettings)
}
