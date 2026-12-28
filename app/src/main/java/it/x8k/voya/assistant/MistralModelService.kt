package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import org.json.JSONObject

interface MistralModelClient {
    fun list(): List<MistralModelOption>
    fun testCredential(): Int
    fun testModel(modelId: String)
}

class MistralModelService(
    endpoint: String,
    private val apiKey: String,
) : MistralModelClient {
    private val endpoint = MistralEndpoint.validate(endpoint)

    override fun list(): List<MistralModelOption> = MistralModelCatalog.parse(getModelsPayload())

    override fun testCredential(): Int {
        val raw = getModelsPayload()
        val payload = try {
            JSONObject(raw)
        } catch (_: Exception) {
            throw AssistantException(
                "Invalid Mistral models response",
                "L'API ha risposto in modo non valido.",
            )
        }
        return payload.optJSONArray("data")?.length()
            ?: throw AssistantException(
                "Invalid Mistral models response",
                "L'API non ha restituito l'elenco dei modelli.",
            )
    }

    override fun testModel(modelId: String) {
        try {
            val raw = MistralHttp.request(
                endpoint,
                apiKey,
                body = buildMistralModelTestRequest(modelId),
            )
            validateModelTestResponse(raw)
        } catch (error: AssistantException) {
            val detail = error.userMessage?.takeIf { it.isNotBlank() }
                ?: "Controlla ID, endpoint e disponibilità del modello."
            throw AssistantException(
                "Mistral model test failed for $modelId: ${error.message}",
                "Test del modello $modelId non riuscito. $detail",
            )
        }
    }

    private fun getModelsPayload(): String = MistralHttp.request(
        MistralEndpoint.modelsEndpoint(endpoint),
        apiKey,
        method = "GET",
    )
}

private fun validateModelTestResponse(payload: String) {
    val root = try {
        JSONObject(payload)
    } catch (_: Exception) {
        throw invalidModelTestResponse()
    }
    val message = root.optJSONArray("choices")
        ?.takeIf { it.length() > 0 }
        ?.optJSONObject(0)
        ?.optJSONObject("message")
        ?: throw invalidModelTestResponse()
    // Il reasoning può consumare il limite di token prima del testo finale.
    // Una risposta chat valida dimostra comunque che il modello è raggiungibile.
    val hasText = MistralMessageContent.text(message).isNotEmpty()
    val hasThinking = MistralMessageContent.hasThinking(message)
    if (!hasText && !hasThinking) {
        throw invalidModelTestResponse()
    }
}

private fun invalidModelTestResponse(): AssistantException = AssistantException(
    "Invalid Mistral model test response",
    "La risposta chat non contiene contenuto valido.",
)
