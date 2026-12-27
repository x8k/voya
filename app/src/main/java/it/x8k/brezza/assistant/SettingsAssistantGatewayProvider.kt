package it.x8k.brezza.assistant

import android.content.Context
import it.x8k.brezza.core.AssistantGateway
import it.x8k.brezza.core.AssistantGatewayProvider
import it.x8k.brezza.core.DemoAssistantGateway

class SettingsAssistantGatewayProvider(context: Context) : AssistantGatewayProvider {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun get(): AssistantGateway {
        if (preferences.getBoolean(KEY_DEMO_MODE, true)) {
            return DemoAssistantGateway()
        }
        return HttpAssistantGateway(
            preferences.getString(KEY_BACKEND_URL, DEFAULT_BACKEND_URL) ?: DEFAULT_BACKEND_URL,
        )
    }

    companion object {
        const val PREFERENCES_NAME = "brezza_settings"
        const val KEY_DEMO_MODE = "demo_mode"
        const val KEY_BACKEND_URL = "backend_url"
        const val DEFAULT_BACKEND_URL = "http://127.0.0.1:8080"
    }
}
