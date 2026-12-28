package it.x8k.brezza.assistant

import android.content.Context
import it.x8k.brezza.core.AssistantException
import it.x8k.brezza.core.MistralSettings
import it.x8k.brezza.core.MistralSettingsStore

class SharedPreferencesMistralSettingsStore(context: Context) : MistralSettingsStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    init {
        preferences.edit().remove(OLD_BACKEND_URL).apply()
    }

    override fun load(): MistralSettings = MistralSettings(
        endpoint = preferences.getString(KEY_ENDPOINT, MistralSettings.DEFAULT_ENDPOINT)
            ?: MistralSettings.DEFAULT_ENDPOINT,
        modelId = preferences.getString(KEY_MODEL, MistralSettings.DEFAULT_MODEL_ID)
            ?: MistralSettings.DEFAULT_MODEL_ID,
        demoMode = preferences.getBoolean(KEY_DEMO_MODE, false),
    )

    override fun save(settings: MistralSettings) {
        val endpoint = MistralEndpoint.validate(settings.endpoint)
        val model = settings.modelId.trim()
        if (model.isEmpty() || model.length > 200) {
            throw AssistantException(
                "Invalid Mistral model",
                "Seleziona un modello Mistral valido.",
            )
        }
        preferences.edit()
            .putString(KEY_ENDPOINT, endpoint)
            .putString(KEY_MODEL, model)
            .putBoolean(KEY_DEMO_MODE, settings.demoMode)
            .remove(OLD_BACKEND_URL)
            .apply()
    }

    companion object {
        const val PREFERENCES_NAME = "brezza_settings"
        private const val KEY_ENDPOINT = "mistral_endpoint"
        private const val KEY_MODEL = "mistral_model"
        private const val KEY_DEMO_MODE = "demo_mode"
        private const val OLD_BACKEND_URL = "backend_url"
    }
}
