package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.AssistantGateway
import it.x8k.voya.core.AssistantGatewayProvider
import it.x8k.voya.core.CredentialStoreException

class MistralAssistantGatewayProvider(
    private val configurationManager: MistralConfigurationManager,
) : AssistantGatewayProvider {
    override fun get(): AssistantGateway {
        val configuration = try {
            configurationManager.readGateway()
        } catch (_: CredentialStoreException) {
            throw AssistantException(
                "Mistral credential unavailable",
                "Credenziale Mistral non disponibile. Controlla la pagina Configurazione.",
            )
        }
        return MistralAssistantGateway(
            configuration.endpoint,
            configuration.modelId,
            configuration.apiKey,
        )
    }
}
