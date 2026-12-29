package it.x8k.voya.assistant

import android.content.Context
import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.MistralSettings
import it.x8k.voya.core.MistralSettingsStore

class SharedPreferencesMistralSettingsStore(context: Context) : MistralSettingsStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    init {
        preferences.edit()
            .remove(OLD_BACKEND_URL)
            .remove(KEY_DEMO_MODE)
            .apply()
    }

    override fun load(): MistralSettings = MistralSettings(
        endpoint = preferences.getString(KEY_ENDPOINT, MistralSettings.DEFAULT_ENDPOINT)
            ?: MistralSettings.DEFAULT_ENDPOINT,
        modelId = preferences.getString(KEY_MODEL, MistralSettings.DEFAULT_MODEL_ID)
            ?: MistralSettings.DEFAULT_MODEL_ID,
        websearchAgentId = preferences.getString(KEY_WEBSEARCH_AGENT_ID, "")?.trim().orEmpty(),
    )

    override fun save(settings: MistralSettings) {
        val endpoint = MistralEndpoint.validate(settings.endpoint)
        val model = settings.modelId.trim()
        if (model.isEmpty() || model.length > 200) {
            throw AssistantException(
                "Invalid Mistral model",
                "Inserisci un modello Mistral valido.",
            )
        }
        val websearchAgentId = MistralSettings.normalizeWebsearchAgentId(settings.websearchAgentId)
        val committed = preferences.edit()
            .putString(KEY_ENDPOINT, endpoint)
            .putString(KEY_MODEL, model)
            .putString(KEY_WEBSEARCH_AGENT_ID, websearchAgentId)
            .remove(OLD_BACKEND_URL)
            .remove(KEY_DEMO_MODE)
            .commit()
        if (!committed) {
            throw AssistantException(
                "Mistral settings save failed",
                "Salvataggio non riuscito. Riprova.",
            )
        }
    }

    companion object {
        const val PREFERENCES_NAME = "voya_settings"
        private const val KEY_ENDPOINT = "mistral_endpoint"
        private const val KEY_MODEL = "mistral_model"
        private const val KEY_WEBSEARCH_AGENT_ID = "mistral_websearch_agent_id"
        private const val KEY_DEMO_MODE = "demo_mode"
        private const val OLD_BACKEND_URL = "backend_url"
    }
}
