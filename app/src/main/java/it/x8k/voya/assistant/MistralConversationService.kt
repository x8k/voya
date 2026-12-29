package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.MistralSettings
import org.json.JSONArray
import org.json.JSONObject

interface MistralConversationClient {
    fun ask(agentId: String, prompt: String): String
}

class MistralConversationService(
    endpoint: String,
    private val apiKey: String,
) : MistralConversationClient {
    private val endpoint = MistralEndpoint.validate(endpoint)

    override fun ask(agentId: String, prompt: String): String {
        val normalizedAgentId = MistralSettings.normalizeWebsearchAgentId(agentId)
        if (normalizedAgentId.isEmpty()) {
            throw AssistantException(
                "Missing Mistral websearch agent ID",
                "Configura l'ID dell'agent di ricerca nella pagina Configurazione.",
            )
        }
        val normalizedPrompt = prompt.trim()
        if (normalizedPrompt.isEmpty()) {
            throw AssistantException(
                "Missing Mistral conversation input",
                "Inserisci un testo da inviare all'agent.",
            )
        }
        val input = JSONObject()
            .put("object", "entry")
            .put("type", "message.input")
            .put("role", "user")
            .put("content", normalizedPrompt)
        val request = JSONObject()
            .put("agent_id", normalizedAgentId)
            .put("inputs", JSONArray().put(input))
            .put("stream", false)
            .put("store", false)
        val raw = MistralHttp.request(
            MistralEndpoint.conversationsEndpoint(endpoint),
            apiKey,
            body = request.toString(),
        )
        return responseText(raw)
    }

    private fun responseText(payload: String): String {
        val root = try {
            JSONObject(payload)
        } catch (_: Exception) {
            throw invalidResponse()
        }
        val outputs = root.optJSONArray("outputs") ?: throw invalidResponse()
        val messages = mutableListOf<String>()
        for (index in 0 until outputs.length()) {
            val output = outputs.optJSONObject(index) ?: continue
            if (output.optString("type") != "message.output" ||
                output.optString("role") != "assistant"
            ) {
                continue
            }
            MistralMessageContent.text(output).takeIf { it.isNotEmpty() }?.let(messages::add)
        }
        return messages.joinToString(" ").trim().ifEmpty { throw invalidResponse() }
    }

    private fun invalidResponse(): AssistantException = AssistantException(
        "Invalid Mistral conversation response",
        "L'agent non ha restituito una risposta testuale valida. Verifica ID e configurazione.",
    )
}
