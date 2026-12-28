package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantContext
import it.x8k.voya.core.AssistantDirective
import it.x8k.voya.core.AssistantGateway

class MistralAssistantGateway(
    endpoint: String,
    private val model: String,
    private val apiKey: String,
) : AssistantGateway {
    private val endpoint = MistralEndpoint.validate(endpoint)

    override fun interpret(command: String, context: AssistantContext): AssistantDirective {
        val request = buildMistralRequest(command, context, model)
        val response = MistralHttp.request(endpoint, apiKey, body = request)
        return parseMistralResponse(response, context)
    }
}
