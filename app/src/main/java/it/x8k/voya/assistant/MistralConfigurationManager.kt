package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.CredentialEndpointStore
import it.x8k.voya.core.CredentialStore
import it.x8k.voya.core.MistralSettings
import it.x8k.voya.core.MistralSettingsStore

data class MistralGatewayConfiguration(
    val endpoint: String,
    val modelId: String,
    val apiKey: String,
)

data class MistralSearchConfiguration(
    val endpoint: String,
    val agentId: String,
    val apiKey: String,
)

class MistralConfigurationManager(
    private val settingsStore: MistralSettingsStore,
    private val credentialStore: CredentialStore,
    private val endpointStore: CredentialEndpointStore,
    val configurationLock: Any,
) {
    fun readGateway(fence: () -> Unit = {}): MistralGatewayConfiguration = synchronized(configurationLock) {
        fence()
        val settings = settingsStore.load()
        val endpoint = MistralEndpoint.validate(settings.endpoint)
        val apiKey = readBoundCredentialLocked(endpoint, fence)
        if (apiKey.isNullOrBlank()) {
            throw missingCredential()
        }
        MistralGatewayConfiguration(endpoint, settings.modelId, apiKey)
    }

    fun readSearchConfiguration(fence: () -> Unit = {}): MistralSearchConfiguration =
        synchronized(configurationLock) {
            fence()
            val settings = settingsStore.load()
            val endpoint = MistralEndpoint.validate(settings.endpoint)
            val agentId = MistralSettings.normalizeWebsearchAgentId(settings.websearchAgentId)
            if (agentId.isEmpty()) {
                throw AssistantException(
                    "Missing Mistral websearch agent ID",
                    "Configura l'ID dell'agent di ricerca nella pagina Configurazione.",
                )
            }
            val apiKey = readBoundCredentialLocked(endpoint, fence)
            if (apiKey.isNullOrBlank()) {
                throw missingCredential()
            }
            MistralSearchConfiguration(endpoint, agentId, apiKey)
        }

    fun readSavedCredential(
        endpoint: String,
        fence: () -> Unit = {},
    ): String = synchronized(configurationLock) {
        fence()
        val normalized = MistralEndpoint.validate(endpoint)
        verifySavedEndpointLocked(normalized, fence)
        val apiKey = readBoundCredentialLocked(normalized, fence)
        if (apiKey.isNullOrBlank()) {
            throw missingCredential()
        }
        apiKey
    }

    fun save(
        settings: MistralSettings,
        newCredential: String?,
        fence: () -> Unit = {},
    ) = synchronized(configurationLock) {
        fence()
        val normalized = normalizeSettings(settings)
        if (newCredential != null) {
            val credential = newCredential.trim()
            if (credential.isEmpty()) {
                throw missingCredential()
            }
            fence()
            endpointStore.writeEndpoint(normalized.endpoint)
            fence()
            credentialStore.writeCredential(credential)
        } else {
            verifySavedEndpointLocked(normalized.endpoint, fence)
            verifyCredentialEndpointLocked(normalized.endpoint, fence)
        }
        fence()
        settingsStore.save(normalized)
    }

    fun clearCredential(fence: () -> Unit = {}) = synchronized(configurationLock) {
        fence()
        credentialStore.clearCredential()
    }

    private fun verifySavedEndpointLocked(endpoint: String, fence: () -> Unit) {
        fence()
        val savedEndpoint = MistralEndpoint.validate(settingsStore.load().endpoint)
        if (savedEndpoint != endpoint) {
            throw AssistantException(
                "Changed Mistral endpoint",
                "Endpoint modificato. Reinserisci la chiave Mistral.",
            )
        }
    }

    private fun readBoundCredentialLocked(
        endpoint: String,
        fence: () -> Unit,
    ): String? {
        verifyCredentialEndpointLocked(endpoint, fence)
        fence()
        return credentialStore.readCredential()
    }

    private fun verifyCredentialEndpointLocked(endpoint: String, fence: () -> Unit) {
        fence()
        if (!credentialStore.hasCredential()) {
            throw missingCredential()
        }
        val storedEndpoint = endpointStore.readEndpoint() ?: throw AssistantException(
            "Mistral credential endpoint confirmation required",
            "Reinserisci la chiave Mistral in Configurazione per associarla a questo endpoint.",
        )
        if (storedEndpoint != endpoint) {
            throw AssistantException(
                "Mistral credential endpoint mismatch",
                "La credenziale non è associata a questo endpoint. Reinseriscila in Configurazione.",
            )
        }
    }

    private fun normalizeSettings(settings: MistralSettings): MistralSettings {
        val endpoint = MistralEndpoint.validate(settings.endpoint)
        val model = settings.modelId.trim()
        if (model.isEmpty() || model.length > 200) {
            throw AssistantException(
                "Invalid Mistral model",
                "Inserisci un modello Mistral valido.",
            )
        }
        return settings.copy(
            endpoint = endpoint,
            modelId = model,
            websearchAgentId = MistralSettings.normalizeWebsearchAgentId(settings.websearchAgentId),
        )
    }

    private fun missingCredential(): AssistantException = AssistantException(
        "Missing Mistral credential",
        "Configura la chiave Mistral nella pagina Configurazione.",
    )
}
