package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import org.json.JSONObject

class MistralModelService(
    endpoint: String,
    private val apiKey: String,
) {
    private val endpoint = MistralEndpoint.validate(endpoint)

    fun list(): List<MistralModelOption> = MistralModelCatalog.parse(getModelsPayload())

    fun testCredential(): Int {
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

    private fun getModelsPayload(): String = MistralHttp.request(
        MistralEndpoint.modelsEndpoint(endpoint),
        apiKey,
        method = "GET",
    )
}
