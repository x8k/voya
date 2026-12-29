package it.x8k.voya.assistant

import android.content.Context
import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.MistralSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SharedPreferencesMistralSettingsStoreTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun loadsDefaultsWhenPreferencesAreEmpty() {
        assertEquals(MistralSettings(), SharedPreferencesMistralSettingsStore(context).load())
    }

    @Test
    fun savesAndReloadsTrimmedSettings() {
        val store = SharedPreferencesMistralSettingsStore(context)
        val expected = MistralSettings(
            endpoint = "https://example.eu/v1/chat/completions",
            modelId = "custom-model",
            websearchAgentId = "ag_123",
        )

        store.save(
            expected.copy(
                modelId = "  custom-model  ",
                websearchAgentId = "  ag_123  ",
            ),
        )

        assertEquals(expected, SharedPreferencesMistralSettingsStore(context).load())
    }

    @Test
    fun blankAgentIdIsAllowed() {
        val store = SharedPreferencesMistralSettingsStore(context)

        store.save(MistralSettings(websearchAgentId = "   "))

        assertEquals("", store.load().websearchAgentId)
    }

    @Test
    fun invalidAgentIdDoesNotOverwriteValidSettings() {
        val store = SharedPreferencesMistralSettingsStore(context)
        val valid = MistralSettings(websearchAgentId = "ag_valid")
        store.save(valid)

        assertThrows(AssistantException::class.java) {
            store.save(valid.copy(websearchAgentId = "x".repeat(201)))
        }

        assertEquals(valid, store.load())
    }

    @Test
    fun invalidModelDoesNotOverwriteValidSettings() {
        val store = SharedPreferencesMistralSettingsStore(context)
        val valid = MistralSettings(modelId = "valid-model")
        store.save(valid)

        listOf("", " ", "x".repeat(201)).forEach { model ->
            assertThrows(AssistantException::class.java) {
                store.save(valid.copy(modelId = model))
            }
        }
        assertEquals(valid, store.load())
    }

    @Test
    fun removesLegacyBackendAndDemoFlags() {
        val preferences = context.getSharedPreferences(
            SharedPreferencesMistralSettingsStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE,
        )
        preferences.edit()
            .putString("backend_url", "https://old.example")
            .putBoolean("demo_mode", true)
            .apply()

        SharedPreferencesMistralSettingsStore(context)

        assertFalse(preferences.contains("backend_url"))
        assertFalse(preferences.contains("demo_mode"))
    }
}
