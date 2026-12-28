package it.x8k.brezza.assistant

import it.x8k.brezza.core.AssistantContext
import it.x8k.brezza.core.AssistantDirective
import it.x8k.brezza.core.AssistantGateway

class MistralAssistantGateway(
    endpoint: String,
    private val model: String,
    private val apiKey: String,
) : AssistantGateway {
    private val endpoint = MistralEndpoint.validate(endpoint)

    override fun interpret(command: String, context: AssistantContext): AssistantDirective {
        val request = buildMistralRequest(command, context, model)
        val response = MistralHttp.request(endpoint, apiKey, body = request)
        return parseMistralResponse(response)
    }
}
