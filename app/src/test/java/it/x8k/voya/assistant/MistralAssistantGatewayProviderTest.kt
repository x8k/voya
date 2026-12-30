package it.x8k.voya.assistant

import com.sun.net.httpserver.HttpServer
import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.ConversationRole
import it.x8k.voya.core.ConversationTurn
import it.x8k.voya.core.CredentialEndpointStore
import it.x8k.voya.core.CredentialProtection
import it.x8k.voya.core.CredentialStore
import it.x8k.voya.core.CredentialStoreException
import it.x8k.voya.core.MistralSettings
import it.x8k.voya.core.MistralSettingsStore
import it.x8k.voya.core.SearchRequest
import java.net.InetSocketAddress
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MistralAssistantGatewayProviderTest {
    private val settingsStore = FakeSettingsStore()
    private val credentialStore = FakeCredentialStore()
    private val endpointStore = FakeEndpointStore()
    private val configurationManager = MistralConfigurationManager(
        settingsStore,
        credentialStore,
        endpointStore,
        configurationLock = Any(),
    )
    private val provider = MistralAssistantGatewayProvider(configurationManager)

    @Test
    fun liveModeUsesSettingsAndSecureCredential() {
        credentialStore.credential = "secret"

        val gateway = provider.get()

        assertTrue(gateway is MistralAssistantGateway)
        assertEquals(1, credentialStore.readCount)
    }

    @Test
    fun blankAgentIdDoesNotDisableOrdinaryChat() {
        settingsStore.settings = MistralSettings(websearchAgentId = "")
        credentialStore.credential = "secret"

        val gateway = provider.get()

        assertTrue(gateway is MistralAssistantGateway)
    }

    @Test
    fun blankAgentIdFailsSearchBeforeCredentialRead() {
        credentialStore.credential = "secret"

        val error = assertThrows(AssistantException::class.java) {
            provider.search(SearchRequest("query", emptyList()))
        }

        assertTrue(error.userMessage.orEmpty().contains("ID"))
        assertEquals(0, credentialStore.readCount)
    }

    @Test
    fun searchUsesInjectedRuntimeClientAfterConfigurationRead() {
        settingsStore.settings = MistralSettings(websearchAgentId = "ag_123")
        credentialStore.credential = "secret"
        val history = listOf(ConversationTurn(ConversationRole.USER, "precedente"))
        val client = object : MistralRuntimeSearchClient {
            override fun search(agentId: String, query: String, history: List<ConversationTurn>): String {
                assertEquals("ag_123", agentId)
                assertEquals("query", query)
                assertEquals(listOf(ConversationTurn(ConversationRole.USER, "precedente")), history)
                return "fake"
            }
        }
        val injectedProvider = MistralAssistantGatewayProvider(configurationManager) { endpoint, apiKey ->
            assertEquals(MistralSettings.DEFAULT_ENDPOINT, endpoint)
            assertEquals("secret", apiKey)
            client
        }

        val answer = injectedProvider.search(SearchRequest("query", history))

        assertEquals("fake", answer)
        assertEquals(1, credentialStore.readCount)
    }

    @Test
    fun searchUsesConfiguredAgentEndpointCredentialAndHistory() {
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val endpoint = "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions"
        var authorization = ""
        var requestBody = ""
        currentServer.createContext("/v1/conversations") { exchange ->
            authorization = exchange.requestHeaders.getFirst("Authorization")
            requestBody = exchange.requestBody.bufferedReader().use { it.readText() }
            val payload = JSONObject()
                .put(
                    "outputs",
                    JSONArray().put(
                        JSONObject()
                            .put("type", "message.output")
                            .put("role", "assistant")
                            .put("content", "OK"),
                    ),
                )
                .toString()
                .toByteArray()
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        currentServer.start()
        settingsStore.settings = MistralSettings(
            endpoint = endpoint,
            websearchAgentId = "ag_configured",
        )
        endpointStore.endpoint = endpoint
        credentialStore.credential = "secret"
        try {
            val answer = provider.search(
                SearchRequest(
                    "nuova domanda",
                    listOf(
                        ConversationTurn(ConversationRole.USER, "prima domanda"),
                        ConversationTurn(ConversationRole.ASSISTANT, "prima risposta"),
                    ),
                ),
            )

            assertEquals("OK", answer)
            assertEquals("Bearer secret", authorization)
            val request = JSONObject(requestBody)
            assertEquals("ag_configured", request.getString("agent_id"))
            val inputs = request.getJSONArray("inputs")
            assertEquals(3, inputs.length())
            assertEquals("prima domanda", inputs.getJSONObject(0).getString("content"))
            assertEquals("prima risposta", inputs.getJSONObject(1).getString("content"))
            assertEquals("nuova domanda", inputs.getJSONObject(2).getString("content"))
        } finally {
            currentServer.stop(0)
        }
    }

    @Test
    fun missingCredentialProducesConfigurationMessage() {
        val error = assertThrows(AssistantException::class.java) { provider.get() }

        assertTrue(error.userMessage.orEmpty().contains("Configurazione"))
    }

    @Test
    fun credentialFailureDoesNotExposeInternalDetails() {
        credentialStore.credential = "secret"
        credentialStore.failure = true

        val error = assertThrows(AssistantException::class.java) { provider.get() }

        assertTrue(error.userMessage.orEmpty().contains("Credenziale Mistral"))
        assertEquals("Mistral credential unavailable", error.message)
    }

    @Test
    fun mismatchedEndpointFailsClosedBeforeCredentialRead() {
        settingsStore.settings = MistralSettings(websearchAgentId = "ag_123")
        credentialStore.credential = "secret"
        endpointStore.endpoint = "https://example.eu/v1/chat/completions"

        val error = assertThrows(AssistantException::class.java) { provider.get() }
        val searchError = assertThrows(AssistantException::class.java) {
            provider.search(SearchRequest("query", emptyList()))
        }

        assertTrue(error.userMessage.orEmpty().contains("endpoint"))
        assertTrue(searchError.userMessage.orEmpty().contains("endpoint"))
        assertEquals(0, credentialStore.readCount)
    }

    private class FakeSettingsStore : MistralSettingsStore {
        var settings = MistralSettings()

        override fun load(): MistralSettings = settings

        override fun save(settings: MistralSettings) {
            this.settings = settings
        }
    }

    private class FakeEndpointStore : CredentialEndpointStore {
        var endpoint: String? = MistralSettings.DEFAULT_ENDPOINT

        override fun readEndpoint(): String? = endpoint

        override fun writeEndpoint(endpoint: String) {
            this.endpoint = endpoint
        }
    }

    private class FakeCredentialStore : CredentialStore {
        var credential: String? = null
        var failure = false
        var readCount = 0

        override fun hasCredential(): Boolean = credential != null

        override fun protection(): CredentialProtection =
            if (credential == null) CredentialProtection.NOT_CONFIGURED else CredentialProtection.ANDROID_KEYSTORE

        override fun readCredential(): String? {
            readCount += 1
            if (failure) {
                throw CredentialStoreException()
            }
            return credential
        }

        override fun writeCredential(credential: String) {
            this.credential = credential
        }

        override fun clearCredential() {
            credential = null
        }
    }
}
