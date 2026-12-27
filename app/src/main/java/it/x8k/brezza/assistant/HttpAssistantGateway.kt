package it.x8k.brezza.assistant

import it.x8k.brezza.core.AssistantContext
import it.x8k.brezza.core.AssistantDirective
import it.x8k.brezza.core.AssistantException
import it.x8k.brezza.core.AssistantGateway
import it.x8k.brezza.core.PhoneNumber
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

class HttpAssistantGateway(
    private val baseUrl: String,
) : AssistantGateway {
    override fun interpret(command: String, context: AssistantContext): AssistantDirective {
        val connection = URL(assistantEndpoint(baseUrl)).openConnection() as HttpURLConnection
        try {
            val body = JSONObject()
                .put("command", command)
                .put(
                    "context",
                    JSONObject()
                        .put("has_pending_notification", context.hasPendingNotification)
                        .put("locale", context.locale),
                )
                .toString()
                .toByteArray(Charsets.UTF_8)
            connection.requestMethod = "POST"
            connection.connectTimeout = 10_000
            connection.readTimeout = 20_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                connection.errorStream?.close()
                throw AssistantException("Unexpected HTTP status")
            }
            val response = connection.inputStream.bufferedReader().use { it.readText() }
            return parseDirective(response)
        } catch (error: AssistantException) {
            throw error
        } catch (_: Exception) {
            throw AssistantException("Request failed")
        } finally {
            connection.disconnect()
        }
    }
}

internal fun assistantEndpoint(baseUrl: String): String {
    val normalized = baseUrl.trim().trimEnd('/')
    val uri = try {
        URI(normalized)
    } catch (_: Exception) {
        throw AssistantException("Invalid backend URL")
    }
    val scheme = uri.scheme?.lowercase()
    val host = uri.host?.lowercase()
    val secure = scheme == "https"
    val loopback = scheme == "http" && host in setOf("127.0.0.1", "localhost", "::1")
    if ((!secure && !loopback) || host == null) {
        throw AssistantException("Backend must use HTTPS or loopback HTTP")
    }
    return "$normalized/v1/assistant/interpret"
}

internal fun parseDirective(payload: String): AssistantDirective {
    val json = try {
        JSONObject(payload)
    } catch (_: Exception) {
        throw AssistantException("Invalid directive")
    }
    return when (val type = json.optString("type")) {
        "read_latest_notification" -> AssistantDirective.ReadLatestNotification
        "dial_phone" -> AssistantDirective.DialPhone(json.phoneNumber())
        "open_signal_chat" -> AssistantDirective.OpenSignalChat(json.phoneNumber())
        "speak" -> AssistantDirective.Speak(json.optString("text").trim().ifEmpty {
            throw AssistantException("Empty speech directive")
        })
        else -> throw AssistantException("Unknown directive: $type")
    }
}

private fun JSONObject.phoneNumber(): String = PhoneNumber.parse(optString("number"))?.value
    ?: throw AssistantException("Invalid phone number")
