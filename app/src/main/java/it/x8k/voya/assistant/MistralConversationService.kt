package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.ConversationRole
import it.x8k.voya.core.ConversationTurn
import it.x8k.voya.core.MistralSettings
import org.json.JSONArray
import org.json.JSONObject

interface MistralConversationClient {
    fun ask(agentId: String, prompt: String): String
}

interface MistralRuntimeSearchClient {
    fun search(agentId: String, query: String, history: List<ConversationTurn>): String
}

class MistralConversationService(
    endpoint: String,
    private val apiKey: String,
) : MistralConversationClient, MistralRuntimeSearchClient {
    private val endpoint = MistralEndpoint.validate(endpoint)

    override fun ask(agentId: String, prompt: String): String =
        search(agentId, prompt, emptyList())

    override fun search(agentId: String, query: String, history: List<ConversationTurn>): String {
        val normalizedAgentId = MistralSettings.normalizeWebsearchAgentId(agentId)
        if (normalizedAgentId.isEmpty()) {
            throw AssistantException(
                "Missing Mistral websearch agent ID",
                "Configura l'ID dell'agent di ricerca nella pagina Configurazione.",
            )
        }
        val normalizedQuery = query.trim()
        if (normalizedQuery.isEmpty()) {
            throw AssistantException(
                "Missing Mistral conversation input",
                "Inserisci un testo da inviare all'agent.",
            )
        }
        val inputs = JSONArray()
        history.forEach { turn ->
            val text = turn.text.trim()
            if (text.isEmpty()) {
                throw AssistantException(
                    "Invalid Mistral conversation history",
                    "La cronologia della ricerca contiene un messaggio vuoto.",
                )
            }
            inputs.put(conversationEntry(turn.role, text))
        }
        inputs.put(conversationEntry(ConversationRole.USER, normalizedQuery))
        val request = JSONObject()
            .put("agent_id", normalizedAgentId)
            .put("inputs", inputs)
            .put("stream", false)
            .put("store", false)
        val raw = MistralHttp.request(
            MistralEndpoint.conversationsEndpoint(endpoint),
            apiKey,
            body = request.toString(),
        )
        return responseText(raw)
    }

    private fun conversationEntry(role: ConversationRole, text: String): JSONObject {
        val entryRole = when (role) {
            ConversationRole.USER -> "user"
            ConversationRole.ASSISTANT -> "assistant"
        }
        val entryType = when (role) {
            ConversationRole.USER -> "message.input"
            ConversationRole.ASSISTANT -> "message.output"
        }
        return JSONObject()
            .put("object", "entry")
            .put("type", entryType)
            .put("role", entryRole)
            .put("content", text)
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
