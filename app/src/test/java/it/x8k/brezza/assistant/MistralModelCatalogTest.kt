package it.x8k.brezza.assistant

import it.x8k.brezza.core.AssistantException
import it.x8k.brezza.core.MistralSettings
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MistralModelCatalogTest {
    @Test
    fun defaultsIncludeCheapestModelAndMistral5Flash() {
        assertEquals(MistralSettings.DEFAULT_MODEL_ID, MistralModelCatalog.defaults.first().id)
        assertEquals("ministral-3b-latest", MistralSettings.DEFAULT_MODEL_ID)
        assertTrue(MistralModelCatalog.defaults.any { it.id == "mistral-5-nano" })
        assertTrue(MistralModelCatalog.defaults.any { it.id == "mistral-5-flash" })
    }

    @Test
    fun parsesDataEnvelopeAndFiltersFunctionCallingChatModels() {
        val payload = JSONObject().put(
            "data",
            JSONArray()
                .put(model("chat-model", chat = true, functionCalling = true))
                .put(model("embedding-model", chat = false, functionCalling = false))
                .put(model("chat-without-tools", chat = true, functionCalling = false)),
        )

        val models = MistralModelCatalog.parse(payload.toString())

        assertEquals(listOf("chat-model"), models.map { it.id })
    }

    @Test
    fun parsesArrayEnvelopeAndRemovesDuplicates() {
        val payload = JSONArray()
            .put(model("chat-model", chat = true, functionCalling = true))
            .put(model("chat-model", chat = true, functionCalling = true))

        val models = MistralModelCatalog.parse(payload.toString())

        assertEquals(1, models.size)
        assertEquals("chat-model", models.single().id)
    }

    @Test
    fun rejectsCatalogWithoutCompatibleModels() {
        val payload = JSONObject().put(
            "data",
            JSONArray().put(model("embedding", chat = false, functionCalling = false)),
        )

        assertThrows(AssistantException::class.java) {
            MistralModelCatalog.parse(payload.toString())
        }
    }

    private fun model(id: String, chat: Boolean, functionCalling: Boolean): JSONObject = JSONObject()
        .put("id", id)
        .put(
            "capabilities",
            JSONObject()
                .put("completion_chat", chat)
                .put("function_calling", functionCalling),
        )
}
