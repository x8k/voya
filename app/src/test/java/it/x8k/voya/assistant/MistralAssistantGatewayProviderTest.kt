package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.CredentialEndpointStore
import it.x8k.voya.core.CredentialProtection
import it.x8k.voya.core.CredentialStore
import it.x8k.voya.core.CredentialStoreException
import it.x8k.voya.core.MistralSettings
import it.x8k.voya.core.MistralSettingsStore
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
        credentialStore.credential = "secret"
        endpointStore.endpoint = "https://example.eu/v1/chat/completions"

        val error = assertThrows(AssistantException::class.java) { provider.get() }

        assertTrue(error.userMessage.orEmpty().contains("endpoint"))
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
