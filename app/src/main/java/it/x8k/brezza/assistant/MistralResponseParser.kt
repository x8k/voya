package it.x8k.brezza.assistant

import it.x8k.brezza.core.AssistantDirective
import it.x8k.brezza.core.AssistantException
import it.x8k.brezza.core.PhoneNumber
import org.json.JSONObject

internal fun parseMistralResponse(payload: String): AssistantDirective {
    val root = try {
        JSONObject(payload)
    } catch (_: Exception) {
        throw invalidResponse()
    }
    val choices = root.optJSONArray("choices") ?: throw invalidResponse()
    val message = choices.optJSONObject(0)?.optJSONObject("message") ?: throw invalidResponse()
    val toolCalls = message.optJSONArray("tool_calls")
    if (toolCalls != null && toolCalls.length() > 0) {
        val function = toolCalls.optJSONObject(0)?.optJSONObject("function") ?: throw invalidResponse()
        val arguments = when (val raw = function.opt("arguments")) {
            is String -> try {
                JSONObject(raw)
            } catch (_: Exception) {
                throw invalidResponse()
            }
            is JSONObject -> raw
            else -> JSONObject()
        }
        return when (val name = function.optString("name")) {
            "read_latest_notification" -> AssistantDirective.ReadLatestNotification
            "dial_phone" -> AssistantDirective.DialPhone(arguments.phoneNumber())
            "open_signal_chat" -> AssistantDirective.OpenSignalChat(arguments.phoneNumber())
            else -> throw AssistantException("Unsupported Mistral tool: $name")
        }
    }
    val content = (message.opt("content") as? String)?.trim().orEmpty()
    return AssistantDirective.Speak(content.ifEmpty { "Non ho capito il comando." })
}

private fun JSONObject.phoneNumber(): String = PhoneNumber.parse(optString("number"))?.value
    ?: throw AssistantException("Invalid phone number")

private fun invalidResponse(): AssistantException = AssistantException("Invalid Mistral response")
