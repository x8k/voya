package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.AssistantGateway
import it.x8k.voya.core.AssistantGatewayProvider
import it.x8k.voya.core.AssistantRequestScope
import it.x8k.voya.core.CredentialStoreException
import it.x8k.voya.core.SearchRequest

class MistralAssistantGatewayProvider(
    private val configurationManager: MistralConfigurationManager,
    private val searchClientFactory: (String, String) -> MistralRuntimeSearchClient =
        { endpoint, apiKey -> MistralConversationService(endpoint, apiKey) },
) : AssistantGatewayProvider {
    override fun newRequestScope(): AssistantRequestScope = MistralRequestScope()

    override fun get(): AssistantGateway {
        val configuration = try {
            configurationManager.readGateway()
        } catch (_: CredentialStoreException) {
            throw credentialUnavailable()
        }
        return MistralAssistantGateway(
            configuration.endpoint,
            configuration.modelId,
            configuration.apiKey,
        )
    }

    override fun search(request: SearchRequest): String {
        val configuration = try {
            configurationManager.readSearchConfiguration()
        } catch (_: CredentialStoreException) {
            throw credentialUnavailable()
        }
        return searchClientFactory(
            configuration.endpoint,
            configuration.apiKey,
        ).search(configuration.agentId, request.query, request.history)
    }

    private fun credentialUnavailable(): AssistantException = AssistantException(
        "Mistral credential unavailable",
        "Credenziale Mistral non disponibile. Controlla la pagina Configurazione.",
    )
}
