package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.AssistantGateway
import it.x8k.voya.core.AssistantGatewayProvider
import it.x8k.voya.core.CredentialStore
import it.x8k.voya.core.CredentialStoreException
import it.x8k.voya.core.DemoAssistantGateway
import it.x8k.voya.core.MistralSettingsStore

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
