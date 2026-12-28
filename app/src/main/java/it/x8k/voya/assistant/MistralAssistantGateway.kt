package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantContext
import it.x8k.voya.core.AssistantDirective
import it.x8k.voya.core.AssistantGateway
import it.x8k.voya.core.DirectiveIntentPolicy

class MistralAssistantGateway(
    endpoint: String,
    private val model: String,
    private val apiKey: String,
) : AssistantGateway {
    private val endpoint = MistralEndpoint.validate(endpoint)

    override fun interpret(command: String, context: AssistantContext): AssistantDirective {
        val request = buildMistralRequest(command, context, model)
        val response = MistralHttp.request(endpoint, apiKey, body = request)
        val directive = try {
            parseMistralResponse(response, context)
        } catch (_: InvalidToolDirectiveException) {
            return interpretWithoutTools(command, context)
        }
        val validated = DirectiveIntentPolicy.validatedDirective(command, directive)
        if (validated != null) {
            return validated
        }
        return interpretWithoutTools(command, context)
    }

    private fun interpretWithoutTools(
        command: String,
        context: AssistantContext,
    ): AssistantDirective {
        val request = buildMistralTextRequest(command, context, model)
        val response = MistralHttp.request(endpoint, apiKey, body = request)
        return parseMistralResponse(response, context, allowTools = false)
    }
}
