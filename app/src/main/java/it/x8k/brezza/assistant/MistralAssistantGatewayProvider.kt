package it.x8k.brezza.assistant

import it.x8k.brezza.core.AssistantException
import it.x8k.brezza.core.AssistantGateway
import it.x8k.brezza.core.AssistantGatewayProvider
import it.x8k.brezza.core.CredentialStore
import it.x8k.brezza.core.CredentialStoreException
import it.x8k.brezza.core.DemoAssistantGateway
import it.x8k.brezza.core.MistralSettingsStore

class MistralAssistantGatewayProvider(
    private val settingsStore: MistralSettingsStore,
    private val credentialStore: CredentialStore,
) : AssistantGatewayProvider {
    override fun get(): AssistantGateway {
        val settings = settingsStore.load()
        if (settings.demoMode) {
            return DemoAssistantGateway()
        }
        val apiKey = try {
            credentialStore.readCredential()
        } catch (_: CredentialStoreException) {
            throw AssistantException(
                "Mistral credential unavailable",
                "Credenziale Mistral non disponibile. Controlla la pagina Configurazione.",
            )
        }
        if (apiKey.isNullOrBlank()) {
            throw AssistantException(
                "Missing Mistral credential",
                "Configura la chiave Mistral nella pagina Configurazione.",
            )
        }
        return MistralAssistantGateway(settings.endpoint, settings.modelId, apiKey)
    }
}
