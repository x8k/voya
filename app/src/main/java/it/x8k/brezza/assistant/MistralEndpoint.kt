package it.x8k.brezza.assistant

import it.x8k.brezza.core.AssistantException
import java.net.URI

object MistralEndpoint {
    private const val CHAT_SUFFIX = "/chat/completions"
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
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.trim('[', ']')?.lowercase()
        val secure = scheme == "https"
        val loopback = scheme == "http" && host in loopbackHosts
        if (host == null || (!secure && !loopback) || uri.userInfo != null || uri.query != null || uri.fragment != null) {
            throw invalidEndpoint()
        }
        return normalized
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

    private fun invalidEndpoint(): AssistantException = AssistantException(
        "Invalid Mistral endpoint",
        "Endpoint Mistral non valido. Usa un URL HTTPS senza credenziali, query o fragment.",
    )
}
