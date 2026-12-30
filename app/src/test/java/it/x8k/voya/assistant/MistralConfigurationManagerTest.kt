package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.CredentialEndpointStore
import it.x8k.voya.core.CredentialProtection
import it.x8k.voya.core.CredentialStore
import it.x8k.voya.core.CredentialStoreException
import it.x8k.voya.core.MistralSettings
import it.x8k.voya.core.MistralSettingsStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MistralConfigurationManagerTest {
    private val events = mutableListOf<String>()
    private val settingsStore = FakeSettingsStore(events)
    private val credentialStore = FakeCredentialStore(events)
    private val endpointStore = FakeEndpointStore(events)
    private val manager = MistralConfigurationManager(
        settingsStore,
        credentialStore,
        endpointStore,
        configurationLock = Any(),
    )

    @Test
    fun readsMatchingEndpointBoundCredential() {
        credentialStore.credential = "secret"
        endpointStore.endpoint = MistralSettings.DEFAULT_ENDPOINT

        val configuration = manager.readGateway()

        assertEquals(MistralSettings.DEFAULT_ENDPOINT, configuration.endpoint)
        assertEquals(MistralSettings.DEFAULT_MODEL_ID, configuration.modelId)
        assertEquals("secret", configuration.apiKey)
    }

    @Test
    fun readsNormalizedSearchAgentWithEndpointBoundCredential() {
        settingsStore.settings = MistralSettings(websearchAgentId = "  ag_123  ")
        credentialStore.credential = "secret"
        endpointStore.endpoint = MistralSettings.DEFAULT_ENDPOINT

        val configuration = manager.readSearchConfiguration()

        assertEquals(MistralSettings.DEFAULT_ENDPOINT, configuration.endpoint)
        assertEquals("ag_123", configuration.agentId)
        assertEquals("secret", configuration.apiKey)
    }

    @Test
    fun blankSearchAgentFailsLocallyWithoutDisablingOrdinaryChat() {
        settingsStore.settings = MistralSettings(websearchAgentId = "   ")
        credentialStore.credential = "secret"
        endpointStore.endpoint = MistralSettings.DEFAULT_ENDPOINT

        val error = assertThrows(AssistantException::class.java) {
            manager.readSearchConfiguration()
        }

        assertTrue(error.userMessage.orEmpty().contains("ID"))
        assertEquals(0, credentialStore.readCount)
        val gateway = manager.readGateway()
        assertEquals(MistralSettings.DEFAULT_MODEL_ID, gateway.modelId)
        assertEquals(1, credentialStore.readCount)
    }

    @Test
    fun equivalentCanonicalEndpointUsesBoundCredential() {
        settingsStore.settings = MistralSettings(
            endpoint = "HTTPS://API.MISTRAL.AI:443/v1/chat/completions",
        )
        credentialStore.credential = "secret"
        endpointStore.endpoint = MistralSettings.DEFAULT_ENDPOINT

        val configuration = manager.readGateway()

        assertEquals(MistralSettings.DEFAULT_ENDPOINT, configuration.endpoint)
        assertEquals("secret", configuration.apiKey)
    }

    @Test
    fun missingEndpointMarkerFailsClosedBeforeCredentialRead() {
        credentialStore.credential = "secret"
        endpointStore.endpoint = null

        val error = assertThrows(AssistantException::class.java) { manager.readGateway() }

        assertTrue(error.userMessage.orEmpty().contains("Reinserisci"))
        assertEquals(0, credentialStore.readCount)
        assertEquals(null, endpointStore.endpoint)
        assertTrue(events.isEmpty())
    }

    @Test
    fun mismatchedEndpointFailsClosedBeforeCredentialRead() {
        settingsStore.settings = MistralSettings(websearchAgentId = "ag_123")
        credentialStore.credential = "secret"
        endpointStore.endpoint = "https://example.eu/v1/chat/completions"

        val error = assertThrows(AssistantException::class.java) { manager.readGateway() }
        val searchError = assertThrows(AssistantException::class.java) {
            manager.readSearchConfiguration()
        }

        assertTrue(error.userMessage.orEmpty().contains("endpoint"))
        assertTrue(searchError.userMessage.orEmpty().contains("endpoint"))
        assertEquals(0, credentialStore.readCount)
    }

    @Test
    fun changedEndpointSavedCredentialReadIsRejected() {
        credentialStore.credential = "secret"
        endpointStore.endpoint = MistralSettings.DEFAULT_ENDPOINT

        assertThrows(AssistantException::class.java) {
            manager.readSavedCredential("https://example.eu/v1/chat/completions")
        }
        assertEquals(0, credentialStore.readCount)
    }

    @Test
    fun saveWritesEndpointBeforeCredentialAndSettings() {
        val endpoint = "https://example.eu/v1/chat/completions"
        val settings = MistralSettings(
            endpoint = endpoint,
            modelId = "  custom-model  ",
            websearchAgentId = "  ag_123  ",
        )

        manager.save(settings, "  new-secret  ")

        assertEquals(
            listOf("endpoint:$endpoint", "credential:new-secret", "settings:$endpoint"),
            events,
        )
        assertEquals("custom-model", settingsStore.settings.modelId)
        assertEquals("ag_123", settingsStore.settings.websearchAgentId)
        assertEquals("new-secret", credentialStore.credential)
    }

    @Test
    fun invalidSettingsDoNotWriteAnything() {
        assertThrows(AssistantException::class.java) {
            manager.save(MistralSettings(websearchAgentId = "x".repeat(201)), "secret")
        }

        assertTrue(events.isEmpty())
    }

    @Test
    fun credentialWriteFailureLeavesMismatchThatFailsClosed() {
        val newEndpoint = "https://example.eu/v1/chat/completions"
        credentialStore.credential = "old-secret"
        endpointStore.endpoint = MistralSettings.DEFAULT_ENDPOINT
        credentialStore.writeFailure = CredentialStoreException()

        assertThrows(CredentialStoreException::class.java) {
            manager.save(MistralSettings(endpoint = newEndpoint), "new-secret")
        }

        assertEquals(MistralSettings.DEFAULT_ENDPOINT, settingsStore.settings.endpoint)
        assertEquals(newEndpoint, endpointStore.endpoint)
        val readsBefore = credentialStore.readCount
        assertThrows(AssistantException::class.java) { manager.readGateway() }
        assertEquals(readsBefore, credentialStore.readCount)
    }

    @Test
    fun settingsFailureAfterCredentialWriteAlsoFailsClosed() {
        val newEndpoint = "https://example.eu/v1/chat/completions"
        credentialStore.credential = "old-secret"
        endpointStore.endpoint = MistralSettings.DEFAULT_ENDPOINT
        settingsStore.saveFailure = AssistantException("save failed")

        assertThrows(AssistantException::class.java) {
            manager.save(MistralSettings(endpoint = newEndpoint), "new-secret")
        }

        assertEquals(MistralSettings.DEFAULT_ENDPOINT, settingsStore.settings.endpoint)
        assertEquals(newEndpoint, endpointStore.endpoint)
        assertEquals("new-secret", credentialStore.credential)
        val readsBefore = credentialStore.readCount
        assertThrows(AssistantException::class.java) { manager.readGateway() }
        assertEquals(readsBefore, credentialStore.readCount)
    }

    @Test
    fun saveAndGatewayReadAreSerialized() {
        val newEndpoint = "https://example.eu/v1/chat/completions"
        credentialStore.credential = "old-secret"
        endpointStore.endpoint = MistralSettings.DEFAULT_ENDPOINT
        val credentialEntered = CountDownLatch(1)
        val releaseCredential = CountDownLatch(1)
        val readerStarted = CountDownLatch(1)
        credentialStore.beforeWrite = {
            credentialEntered.countDown()
            check(releaseCredential.await(5, TimeUnit.SECONDS))
        }
        val saveError = AtomicReference<Throwable?>()
        val readError = AtomicReference<Throwable?>()
        val configuration = AtomicReference<MistralGatewayConfiguration?>()
        val saver = thread {
            try {
                manager.save(MistralSettings(endpoint = newEndpoint), "new-secret")
            } catch (error: Throwable) {
                saveError.set(error)
            }
        }
        check(credentialEntered.await(5, TimeUnit.SECONDS))
        val reader = thread {
            readerStarted.countDown()
            try {
                configuration.set(manager.readGateway())
            } catch (error: Throwable) {
                readError.set(error)
            }
        }
        check(readerStarted.await(5, TimeUnit.SECONDS))
        awaitMonitorBlocked(reader)

        releaseCredential.countDown()
        saver.join(5_000)
        reader.join(5_000)

        assertFalse(saver.isAlive)
        assertFalse(reader.isAlive)
        assertEquals(null, saveError.get())
        assertEquals(null, readError.get())
        assertEquals(newEndpoint, configuration.get()?.endpoint)
        assertEquals("new-secret", configuration.get()?.apiKey)
    }

    @Test
    fun closedFenceStopsQueuedSaveBeforeAnyWrite() {
        val closed = AtomicBoolean(false)
        val error = AtomicReference<Throwable?>()
        var worker: Thread? = null
        synchronized(manager.configurationLock) {
            worker = thread {
                try {
                    manager.save(MistralSettings(), "secret") {
                        if (closed.get()) {
                            throw AssistantException("closed")
                        }
                    }
                } catch (throwable: Throwable) {
                    error.set(throwable)
                }
            }
            awaitMonitorBlocked(worker!!)
            closed.set(true)
        }

        worker!!.join(5_000)

        assertFalse(worker!!.isAlive)
        assertEquals("closed", error.get()?.message)
        assertTrue(events.isEmpty())
    }

    @Test
    fun closedFenceStopsQueuedClearBeforeAnyWrite() {
        credentialStore.credential = "secret"
        val closed = AtomicBoolean(false)
        val error = AtomicReference<Throwable?>()
        var worker: Thread? = null
        synchronized(manager.configurationLock) {
            worker = thread {
                try {
                    manager.clearCredential {
                        if (closed.get()) {
                            throw AssistantException("closed")
                        }
                    }
                } catch (throwable: Throwable) {
                    error.set(throwable)
                }
            }
            awaitMonitorBlocked(worker!!)
            closed.set(true)
        }

        worker!!.join(5_000)

        assertFalse(worker!!.isAlive)
        assertEquals("closed", error.get()?.message)
        assertEquals("secret", credentialStore.credential)
        assertTrue(events.isEmpty())
    }

    @Test
    fun closureBetweenWritesLeavesFailClosedMismatch() {
        val newEndpoint = "https://example.eu/v1/chat/completions"
        credentialStore.credential = "old-secret"
        endpointStore.endpoint = MistralSettings.DEFAULT_ENDPOINT
        var fenceCalls = 0

        val error = assertThrows(AssistantException::class.java) {
            manager.save(MistralSettings(endpoint = newEndpoint), "new-secret") {
                fenceCalls += 1
                if (fenceCalls == 3) {
                    throw AssistantException("closed")
                }
            }
        }

        assertEquals("closed", error.message)
        assertEquals(listOf("endpoint:$newEndpoint"), events)
        assertEquals("old-secret", credentialStore.credential)
        assertEquals(MistralSettings.DEFAULT_ENDPOINT, settingsStore.settings.endpoint)
        val readsBefore = credentialStore.readCount
        assertThrows(AssistantException::class.java) { manager.readGateway() }
        assertEquals(readsBefore, credentialStore.readCount)
    }

    private fun awaitMonitorBlocked(thread: Thread) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (thread.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.yield()
        }
        assertEquals(Thread.State.BLOCKED, thread.state)
    }

    private class FakeSettingsStore(
        private val events: MutableList<String>,
    ) : MistralSettingsStore {
        var settings = MistralSettings()
        var saveFailure: Exception? = null

        override fun load(): MistralSettings = settings

        override fun save(settings: MistralSettings) {
            events += "settings:${settings.endpoint}"
            saveFailure?.let { throw it }
            this.settings = settings
        }
    }

    private class FakeEndpointStore(
        private val events: MutableList<String>,
    ) : CredentialEndpointStore {
        var endpoint: String? = null

        override fun readEndpoint(): String? = endpoint

        override fun writeEndpoint(endpoint: String) {
            events += "endpoint:$endpoint"
            this.endpoint = endpoint
        }
    }

    private class FakeCredentialStore(
        private val events: MutableList<String>,
    ) : CredentialStore {
        var credential: String? = null
        var readCount = 0
        var writeFailure: Exception? = null
        var beforeWrite: () -> Unit = {}

        override fun hasCredential(): Boolean = credential != null

        override fun protection(): CredentialProtection =
            if (credential == null) CredentialProtection.NOT_CONFIGURED else CredentialProtection.ANDROID_KEYSTORE

        override fun readCredential(): String? {
            readCount += 1
            return credential
        }

        override fun writeCredential(credential: String) {
            events += "credential:$credential"
            beforeWrite()
            writeFailure?.let { throw it }
            this.credential = credential
        }

        override fun clearCredential() {
            credential = null
            events += "clear"
        }
    }
}
