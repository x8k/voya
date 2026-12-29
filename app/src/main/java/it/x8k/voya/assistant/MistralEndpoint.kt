package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import java.net.URI

object MistralEndpoint {
    private const val CHAT_SUFFIX = "/chat/completions"
    private const val CONVERSATIONS_SUFFIX = "/conversations"
    private val loopbackHosts = setOf("127.0.0.1", "localhost", "::1")

    fun validate(raw: String): String {
        val normalized = raw.trim()
        if (normalized.isEmpty() || normalized.length > 2_048) {
            throw invalidEndpoint()
        }
        val uri = try {
            URI(normalized)
        } catch (_: Exception) {
            throw invalidEndpoint()
        }
        val scheme = uri.scheme?.lowercase() ?: throw invalidEndpoint()
        val host = uri.host?.trim('[', ']')?.lowercase() ?: throw invalidEndpoint()
        val secure = scheme == "https"
        val loopback = scheme == "http" && host in loopbackHosts
        if ((!secure && !loopback) || uri.userInfo != null || uri.query != null || uri.fragment != null) {
            throw invalidEndpoint()
        }
        val defaultPort = (secure && uri.port == 443) || (loopback && uri.port == 80)
        val canonicalHost = if (host.contains(':')) "[$host]" else host
        val canonicalPort = if (uri.port >= 0 && !defaultPort) ":${uri.port}" else ""
        return "$scheme://$canonicalHost$canonicalPort${uri.rawPath.orEmpty()}"
    }

    fun modelsEndpoint(chatEndpoint: String): String {
        val normalized = validate(chatEndpoint)
        if (!normalized.endsWith(CHAT_SUFFIX)) {
            throw AssistantException(
                "Invalid Mistral models endpoint",
                "L'endpoint non termina con /chat/completions: aggiornamento modelli non disponibile.",
            )
        }
        return normalized.removeSuffix(CHAT_SUFFIX) + "/models"
    }

    fun conversationsEndpoint(chatEndpoint: String): String {
        val normalized = validate(chatEndpoint)
        if (!normalized.endsWith(CHAT_SUFFIX)) {
            throw AssistantException(
                "Invalid Mistral conversations endpoint",
                "L'endpoint non termina con /chat/completions: test dell'agent non disponibile.",
            )
        }
        return normalized.removeSuffix(CHAT_SUFFIX) + CONVERSATIONS_SUFFIX
    }

    private fun invalidEndpoint(): AssistantException = AssistantException(
        "Invalid Mistral endpoint",
        "Endpoint Mistral non valido. Usa un URL HTTPS senza credenziali, query o fragment.",
    )
}
