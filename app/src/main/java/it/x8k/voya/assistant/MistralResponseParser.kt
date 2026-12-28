package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantContext
import it.x8k.voya.core.AssistantDirective
import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.PhoneNumber
import it.x8k.voya.core.SignalLinkBuilder
import org.json.JSONObject

internal fun parseMistralResponse(
    payload: String,
    context: AssistantContext = AssistantContext(hasPendingNotification = false),
): AssistantDirective {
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
            "read_latest_notification" -> {
                if (!context.allowNotificationRead || !context.hasPendingNotification) {
                    throw AssistantException(
                        "Notification reading is outside the interaction window",
                        "Per leggere la notifica, premi il pulsante entro 4 secondi dal segnale.",
                    )
                }
                AssistantDirective.ReadLatestNotification
            }
            "dial_phone" -> AssistantDirective.DialPhone(arguments.phoneNumber())
            "open_signal_chat" -> AssistantDirective.OpenSignalChat(arguments.signalPhoneNumber())
            else -> throw AssistantException("Unsupported Mistral tool: $name")
        }
    }
    val content = (message.opt("content") as? String)?.trim().orEmpty()
    return AssistantDirective.Speak(content.ifEmpty { "Non ho capito il comando." })
}

private fun JSONObject.phoneNumber(): String = PhoneNumber.parse(optString("number"))?.value
    ?: throw AssistantException("Invalid phone number")

private fun JSONObject.signalPhoneNumber(): String {
    val number = phoneNumber()
    if (!number.startsWith("+")) {
        throw AssistantException(
            "Invalid Signal phone number",
            SignalLinkBuilder.INTERNATIONAL_NUMBER_MESSAGE,
        )
    }
    return number
}

private fun invalidResponse(): AssistantException = AssistantException("Invalid Mistral response")
