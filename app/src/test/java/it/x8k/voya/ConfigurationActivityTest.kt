package it.x8k.voya

import android.content.Context
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import it.x8k.voya.assistant.MistralConversationClient
import it.x8k.voya.assistant.MistralModelCatalog
import it.x8k.voya.assistant.MistralModelClient
import it.x8k.voya.assistant.MistralModelOption
import it.x8k.voya.assistant.SharedPreferencesMistralSettingsStore
import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.CredentialProtection
import it.x8k.voya.core.MistralSettings
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConfigurationActivityTest {
    private val controllers = mutableListOf<ActivityController<ConfigurationActivity>>()

    @After
    fun destroyActivities() {
        controllers.forEach { it.destroy() }
        controllers.clear()
    }

    @Test
    fun modelDropdownShowsIdsAndPricesAndAllowsSelection() {
        val activity = launch()
        val spinner = activity.findViewById<Spinner>(R.id.model_spinner)
        assertNotNull("Il menu dei modelli deve essere uno Spinner", spinner)
        assertEquals(MistralModelCatalog.defaults.size, spinner.adapter.count)
        val expectedPrices = mapOf(
            "ministral-3b-latest" to listOf("0,10 USD/M input", "0,10 USD/M output"),
            "mistral-5-nano" to listOf("0,105 USD/M input", "0,30 USD/M output"),
            "mistral-5-flash" to listOf("0,21 USD/M input", "0,60 USD/M output"),
        )

        MistralModelCatalog.defaults.forEachIndexed { index, option ->
            assertEquals(option.id, (spinner.adapter.getItem(index) as MistralModelOption).id)
            val view = spinner.adapter.getDropDownView(index, null, spinner)
            val textView = view.findViewById<TextView>(android.R.id.text1)
            val text = textView.text.toString()
            assertTrue("Il prezzo deve essere leggibile su più righe", textView.maxLines > 1)
            assertTrue(text, text.contains(option.id))
            expectedPrices.getValue(option.id).forEach { price ->
                assertTrue("Prezzo mancante per ${option.id}: $text", text.contains(price))
            }
        }

        spinner.setSelection(1)

        assertEquals(1, spinner.selectedItemPosition)
        assertEquals(
            "mistral-5-nano",
            (spinner.adapter.getItem(spinner.selectedItemPosition) as MistralModelOption).id,
        )
    }

    @Test
    fun selectedModelAndAgentArePersistedWhenSaving() {
        seedCredentialMarker()
        val activity = launch()
        activity.findViewById<Spinner>(R.id.model_spinner).setSelection(1)
        activity.findViewById<EditText>(R.id.config_agent_id_input).setText("  ag_saved  ")

        assertTrue(activity.findViewById<Button>(R.id.config_save_button).performClick())

        awaitStatus(activity, activity.getString(R.string.config_saved))
        val settings = SharedPreferencesMistralSettingsStore(activity).load()
        assertEquals("mistral-5-nano", settings.modelId)
        assertEquals("ag_saved", settings.websearchAgentId)
    }

    @Test
    fun saveWithoutCredentialDoesNotPersistSelection() {
        val activity = launch()
        activity.findViewById<Spinner>(R.id.model_spinner).setSelection(1)

        assertTrue(activity.findViewById<Button>(R.id.config_save_button).performClick())

        assertEquals(
            activity.getString(R.string.config_key_required),
            activity.findViewById<TextView>(R.id.config_status_text).text.toString(),
        )
        assertEquals(
            MistralSettings.DEFAULT_MODEL_ID,
            SharedPreferencesMistralSettingsStore(activity).load().modelId,
        )
    }

    @Test
    fun savedCustomModelRemainsVisibleAndSelectable() {
        val app = RuntimeEnvironment.getApplication()
        SharedPreferencesMistralSettingsStore(app).save(
            MistralSettings(modelId = "custom-model"),
        )

        val activity = launch()
        val spinner = activity.findViewById<Spinner>(R.id.model_spinner)

        assertEquals(MistralModelCatalog.defaults.size + 1, spinner.adapter.count)
        val customIndex = spinner.adapter.count - 1
        assertEquals(customIndex, spinner.selectedItemPosition)
        assertEquals("custom-model", (spinner.adapter.getItem(customIndex) as MistralModelOption).id)
        val view = spinner.adapter.getDropDownView(customIndex, null, spinner)
        assertEquals(
            activity.getString(R.string.config_model_price_unavailable, "custom-model"),
            view.findViewById<TextView>(android.R.id.text1).text.toString(),
        )
    }

    @Test
    fun refreshUsesListAndPreservesTheCurrentSelection() {
        val remoteModels = listOf(
            MistralModelCatalog.defaults.first { it.id == "mistral-5-nano" },
            MistralModelOption("remote-custom", "remote-custom"),
        )
        val client = FakeModelClient(remoteModels)
        val endpoint = AtomicReference<String>()
        val apiKey = AtomicReference<String>()
        val activity = launch { endpointValue, apiKeyValue ->
            endpoint.set(endpointValue)
            apiKey.set(apiKeyValue)
            client
        }
        activity.findViewById<Spinner>(R.id.model_spinner).setSelection(1)
        activity.findViewById<EditText>(R.id.config_api_key_input).setText("test-secret")

        assertTrue(activity.findViewById<Button>(R.id.config_refresh_button).performClick())

        awaitStatus(activity, activity.getString(R.string.config_models_updated))
        assertEquals(1, client.listCalls)
        assertEquals(0, client.credentialCalls)
        assertEquals(MistralSettings.DEFAULT_ENDPOINT, endpoint.get())
        assertEquals("test-secret", apiKey.get())
        val spinner = activity.findViewById<Spinner>(R.id.model_spinner)
        assertEquals(remoteModels.map { it.id }, spinner.modelIds())
        assertEquals(
            "mistral-5-nano",
            (spinner.adapter.getItem(spinner.selectedItemPosition) as MistralModelOption).id,
        )
        val customView = spinner.adapter.getDropDownView(1, null, spinner)
        assertEquals(
            activity.getString(R.string.config_model_price_unavailable, "remote-custom"),
            customView.findViewById<TextView>(android.R.id.text1).text.toString(),
        )
    }

    @Test
    fun testApiChecksCredentialAndSelectedModelWithoutReplacingModels() {
        val client = FakeModelClient(MistralModelCatalog.defaults, credentialResult = 7)
        val activity = launch { _, _ -> client }
        activity.findViewById<EditText>(R.id.config_api_key_input).setText("test-secret")
        val spinner = activity.findViewById<Spinner>(R.id.model_spinner)
        spinner.setSelection(1)
        val initialModels = spinner.modelIds()
        val button = activity.findViewById<Button>(R.id.config_test_button)
        assertEquals("Testa API e token", button.text.toString())

        assertTrue(button.performClick())

        awaitStatus(
            activity,
            activity.getString(R.string.config_api_test_ok, "mistral-5-nano", 7),
        )
        assertEquals(0, client.listCalls)
        assertEquals(1, client.credentialCalls)
        assertEquals(1, client.modelCalls)
        assertEquals("mistral-5-nano", client.testedModel)
        assertEquals(initialModels, spinner.modelIds())
    }

    @Test
    fun testApiFailsWhenSelectedModelIsNotUsable() {
        val client = FakeModelClient(
            MistralModelCatalog.defaults,
            modelFailure = AssistantException("invalid_model", "Modello non utilizzabile"),
        )
        val activity = launch { _, _ -> client }
        activity.findViewById<EditText>(R.id.config_api_key_input).setText("test-secret")
        activity.findViewById<Spinner>(R.id.model_spinner).setSelection(1)

        assertTrue(activity.findViewById<Button>(R.id.config_test_button).performClick())

        awaitStatus(activity, "Modello non utilizzabile")
        assertEquals(1, client.credentialCalls)
        assertEquals(1, client.modelCalls)
        assertEquals("mistral-5-nano", client.testedModel)
    }

    @Test
    fun agentTestUsesCurrentUnsavedValuesWithoutSaving() {
        val client = FakeConversationClient()
        val endpoint = AtomicReference<String>()
        val apiKey = AtomicReference<String>()
        val activity = launch(
            conversationFactory = { endpointValue, apiKeyValue ->
                endpoint.set(endpointValue)
                apiKey.set(apiKeyValue)
                client
            },
        )
        val changedEndpoint = "https://example.eu/v1/chat/completions"
        val settingsBefore = SharedPreferencesMistralSettingsStore(activity).load()
        activity.findViewById<EditText>(R.id.config_endpoint_input).setText(changedEndpoint)
        activity.findViewById<EditText>(R.id.config_api_key_input).setText("  entered-secret  ")
        activity.findViewById<EditText>(R.id.config_agent_id_input).setText("  ag_current  ")

        assertTrue(activity.findViewById<Button>(R.id.config_test_agent_button).performClick())

        awaitStatus(activity, activity.getString(R.string.config_agent_test_ok))
        assertEquals(changedEndpoint, endpoint.get())
        assertEquals("entered-secret", apiKey.get())
        assertEquals(1, client.calls)
        assertEquals("ag_current", client.testedAgentId)
        assertEquals(AGENT_TEST_PROMPT, client.testedPrompt)
        assertEquals(settingsBefore, SharedPreferencesMistralSettingsStore(activity).load())
    }

    @Test
    fun blankAgentTestFailsLocallyWithoutCallingClient() {
        var factoryCalls = 0
        val activity = launch(
            conversationFactory = { _, _ ->
                factoryCalls += 1
                FakeConversationClient()
            },
        )
        activity.findViewById<EditText>(R.id.config_api_key_input).setText("test-secret")
        activity.findViewById<EditText>(R.id.config_agent_id_input).setText("   ")
        val button = activity.findViewById<Button>(R.id.config_test_agent_button)

        assertTrue(button.performClick())

        assertEquals(
            activity.getString(R.string.config_agent_id_required),
            activity.findViewById<TextView>(R.id.config_status_text).text.toString(),
        )
        assertEquals(0, factoryCalls)
        assertTrue(button.isEnabled)
    }

    @Test
    fun changedEndpointAgentTestDoesNotReuseSavedCredential() {
        seedCredentialMarker()
        var factoryCalls = 0
        val activity = launch(
            conversationFactory = { _, _ ->
                factoryCalls += 1
                FakeConversationClient()
            },
        )
        activity.findViewById<EditText>(R.id.config_endpoint_input).setText(
            "https://example.eu/v1/chat/completions",
        )
        activity.findViewById<EditText>(R.id.config_agent_id_input).setText("ag_current")

        assertTrue(activity.findViewById<Button>(R.id.config_test_agent_button).performClick())

        assertEquals(
            activity.getString(R.string.config_changed_endpoint_key_required),
            activity.findViewById<TextView>(R.id.config_status_text).text.toString(),
        )
        assertEquals(0, factoryCalls)
    }

    @Test
    fun changedEndpointSaveWithBlankCredentialDoesNotChangeSettings() {
        seedCredentialMarker()
        val activity = launch()
        val store = SharedPreferencesMistralSettingsStore(activity)
        val settingsBefore = store.load()
        activity.findViewById<EditText>(R.id.config_endpoint_input).setText(
            "https://example.eu/v1/chat/completions",
        )
        activity.findViewById<EditText>(R.id.config_agent_id_input).setText("ag_current")

        assertTrue(activity.findViewById<Button>(R.id.config_save_button).performClick())

        assertEquals(
            activity.getString(R.string.config_changed_endpoint_key_required),
            activity.findViewById<TextView>(R.id.config_status_text).text.toString(),
        )
        assertEquals(settingsBefore, store.load())
    }

    @Test
    fun invalidAgentIdDoesNotPartiallyReplaceCredentialOrSettings() {
        seedCredentialMarker()
        val activity = launch()
        val store = SharedPreferencesMistralSettingsStore(activity)
        val settingsBefore = store.load()
        val preferences = activity.getSharedPreferences("voya_credentials", Context.MODE_PRIVATE)
        val credentialBefore = preferences.getString("mistral_api_key_encrypted", null)
        activity.findViewById<EditText>(R.id.config_api_key_input).setText("new-secret")
        activity.findViewById<EditText>(R.id.config_agent_id_input).setText("x".repeat(201))

        assertTrue(activity.findViewById<Button>(R.id.config_save_button).performClick())

        val status = activity.findViewById<TextView>(R.id.config_status_text).text.toString()
        assertTrue(status, status.contains("200"))
        assertEquals(settingsBefore, store.load())
        assertEquals(credentialBefore, preferences.getString("mistral_api_key_encrypted", null))
    }

    @Test
    fun agentTestFailureReenablesControls() {
        val client = FakeConversationClient(
            failure = AssistantException("invalid_agent", "Agent non valido"),
        )
        val activity = launch(conversationFactory = { _, _ -> client })
        activity.findViewById<EditText>(R.id.config_api_key_input).setText("test-secret")
        activity.findViewById<EditText>(R.id.config_agent_id_input).setText("ag_invalid")

        assertTrue(activity.findViewById<Button>(R.id.config_test_agent_button).performClick())

        awaitStatus(activity, "Agent non valido")
        assertEquals(1, client.calls)
        assertTrue(activity.findViewById<EditText>(R.id.config_agent_id_input).isEnabled)
        assertTrue(activity.findViewById<Button>(R.id.config_test_agent_button).isEnabled)
        assertTrue(activity.findViewById<Button>(R.id.config_test_button).isEnabled)
    }

    @Test
    fun agentTestBusyStateDisablesControlsAndRejectsDoubleTap() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val client = FakeConversationClient(
            beforeReturn = {
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
            },
        )
        val activity = launch(conversationFactory = { _, _ -> client })
        activity.findViewById<EditText>(R.id.config_api_key_input).setText("test-secret")
        activity.findViewById<EditText>(R.id.config_agent_id_input).setText("ag_current")
        val agentButton = activity.findViewById<Button>(R.id.config_test_agent_button)

        assertTrue(agentButton.performClick())
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertFalse(activity.findViewById<EditText>(R.id.config_agent_id_input).isEnabled)
            assertFalse(agentButton.isEnabled)
            assertFalse(activity.findViewById<Button>(R.id.config_test_button).isEnabled)
            agentButton.performClick()
            assertEquals(1, client.calls)
        } finally {
            release.countDown()
        }

        awaitStatus(activity, activity.getString(R.string.config_agent_test_ok))
        assertTrue(activity.findViewById<EditText>(R.id.config_agent_id_input).isEnabled)
        assertTrue(agentButton.isEnabled)
        assertTrue(activity.findViewById<Button>(R.id.config_test_button).isEnabled)
    }

    @Test
    fun destroyBeforeClientCallPreventsStaleAgentRequest() {
        val factoryEntered = CountDownLatch(1)
        val releaseFactory = CountDownLatch(1)
        val factoryReturned = CountDownLatch(1)
        val unexpectedCall = CountDownLatch(1)
        val client = FakeConversationClient(beforeReturn = { unexpectedCall.countDown() })
        val activity = launch(
            conversationFactory = { _, _ ->
                factoryEntered.countDown()
                awaitUninterruptibly(releaseFactory)
                factoryReturned.countDown()
                client
            },
        )
        activity.findViewById<EditText>(R.id.config_api_key_input).setText("test-secret")
        activity.findViewById<EditText>(R.id.config_agent_id_input).setText("ag_current")
        val controller = controllers.last()

        assertTrue(activity.findViewById<Button>(R.id.config_test_agent_button).performClick())
        assertTrue(factoryEntered.await(5, TimeUnit.SECONDS))
        controller.destroy()
        controllers.remove(controller)
        releaseFactory.countDown()

        assertTrue(factoryReturned.await(5, TimeUnit.SECONDS))
        assertFalse(unexpectedCall.await(250, TimeUnit.MILLISECONDS))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, client.calls)
        assertFalse(
            activity.findViewById<TextView>(R.id.config_status_text).text.toString() ==
                activity.getString(R.string.config_agent_test_ok),
        )
    }

    @Test
    fun destroyWhileSaveIsQueuedPreventsConfigurationWrites() {
        seedCredentialMarker()
        val activity = launch()
        val manager = (activity.application as VoyaApplication).container.configurationManager
        val store = SharedPreferencesMistralSettingsStore(activity)
        val settingsBefore = store.load()
        val preferences = activity.getSharedPreferences("voya_credentials", Context.MODE_PRIVATE)
        val credentialBefore = preferences.getString("mistral_api_key_encrypted", null)
        val endpointBefore = preferences.getString("mistral_credential_endpoint", null)
        val existingThreads = Thread.getAllStackTraces().keys
        activity.findViewById<EditText>(R.id.config_endpoint_input).setText(
            "https://example.eu/v1/chat/completions",
        )
        activity.findViewById<EditText>(R.id.config_api_key_input).setText("new-secret")
        activity.findViewById<EditText>(R.id.config_agent_id_input).setText("ag_new")
        val controller = controllers.last()
        var worker: Thread? = null

        synchronized(manager.configurationLock) {
            assertTrue(activity.findViewById<Button>(R.id.config_save_button).performClick())
            worker = awaitNewConfigurationWorker(existingThreads)
            controller.destroy()
            controllers.remove(controller)
        }

        worker!!.join(5_000)
        assertFalse(worker!!.isAlive)
        assertEquals(settingsBefore, store.load())
        assertEquals(credentialBefore, preferences.getString("mistral_api_key_encrypted", null))
        assertEquals(endpointBefore, preferences.getString("mistral_credential_endpoint", null))
    }

    @Test
    fun refreshRetainsSelectedModelMissingFromRemoteCatalog() {
        val remoteModels = listOf(
            MistralModelCatalog.defaults.first { it.id == "mistral-5-flash" },
        )
        val client = FakeModelClient(remoteModels)
        val activity = launch { _, _ -> client }
        activity.findViewById<EditText>(R.id.config_api_key_input).setText("test-secret")
        val spinner = activity.findViewById<Spinner>(R.id.model_spinner)
        spinner.setSelection(1)

        assertTrue(activity.findViewById<Button>(R.id.config_refresh_button).performClick())

        awaitStatus(activity, activity.getString(R.string.config_models_updated))
        assertEquals(
            listOf("mistral-5-flash", "mistral-5-nano"),
            spinner.modelIds(),
        )
        assertEquals(
            "mistral-5-nano",
            (spinner.adapter.getItem(spinner.selectedItemPosition) as MistralModelOption).id,
        )
    }

    private fun launch(
        conversationFactory: ((String, String) -> MistralConversationClient)? = null,
        factory: ((String, String) -> MistralModelClient)? = null,
    ): ConfigurationActivity {
        val controller = Robolectric.buildActivity(ConfigurationActivity::class.java)
        controllers.add(controller)
        if (factory != null) {
            controller.get().modelClientFactory = factory
        }
        if (conversationFactory != null) {
            controller.get().conversationClientFactory = conversationFactory
        }
        controller.setup()
        return controller.get()
    }

    private fun seedCredentialMarker() {
        val preferences = RuntimeEnvironment.getApplication().getSharedPreferences(
            "voya_credentials",
            Context.MODE_PRIVATE,
        )
        preferences.edit()
            .putString("mistral_api_key_encrypted", "test-double-not-a-real-credential")
            .putString("mistral_credential_endpoint", MistralSettings.DEFAULT_ENDPOINT)
            .putString("keystore_protection", CredentialProtection.ANDROID_KEYSTORE.name)
            .apply()
    }

    private fun awaitNewConfigurationWorker(existingThreads: Set<Thread>): Thread {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            val worker = Thread.getAllStackTraces().keys.firstOrNull { thread ->
                thread !in existingThreads &&
                    thread.state == Thread.State.BLOCKED &&
                    thread.stackTrace.any { frame ->
                        frame.className.contains("MistralConfigurationManager")
                    }
            }
            if (worker != null) {
                return worker
            }
            Thread.yield()
        }
        throw AssertionError("Configuration worker did not queue on the manager lock")
    }

    private fun awaitUninterruptibly(latch: CountDownLatch) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            try {
                if (latch.await(100, TimeUnit.MILLISECONDS)) {
                    return
                }
            } catch (_: InterruptedException) {
                // The request-scope check, not thread interruption, must fence the stale call.
            }
        }
        throw AssertionError("Timeout waiting for test latch")
    }

    private fun awaitStatus(activity: ConfigurationActivity, expected: String) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (activity.findViewById<TextView>(R.id.config_status_text).text.toString() == expected) {
                return
            }
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Timeout nell'aggiornamento della UI", expected,
            activity.findViewById<TextView>(R.id.config_status_text).text.toString(),
        )
    }

    private fun Spinner.modelIds(): List<String> =
        (0 until adapter.count).map { index ->
            (adapter.getItem(index) as MistralModelOption).id
        }

    private class FakeConversationClient(
        private val failure: AssistantException? = null,
        private val beforeReturn: () -> Unit = {},
    ) : MistralConversationClient {
        @Volatile
        var calls = 0
            private set

        @Volatile
        var testedAgentId: String? = null
            private set

        @Volatile
        var testedPrompt: String? = null
            private set

        override fun ask(agentId: String, prompt: String): String {
            calls += 1
            testedAgentId = agentId
            testedPrompt = prompt
            beforeReturn()
            failure?.let { throw it }
            return "OK"
        }
    }

    private class FakeModelClient(
        private val models: List<MistralModelOption>,
        private val credentialResult: Int = 1,
        private val modelFailure: AssistantException? = null,
    ) : MistralModelClient {
        @Volatile
        var listCalls = 0
            private set

        @Volatile
        var credentialCalls = 0
            private set

        @Volatile
        var modelCalls = 0
            private set

        @Volatile
        var testedModel: String? = null
            private set

        override fun list(): List<MistralModelOption> {
            listCalls += 1
            return models
        }

        override fun testCredential(): Int {
            credentialCalls += 1
            return credentialResult
        }

        override fun testModel(modelId: String) {
            modelCalls += 1
            testedModel = modelId
            modelFailure?.let { throw it }
        }
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
