package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import java.io.Reader
import java.net.HttpURLConnection
import java.net.URL

internal object MistralHttp {
    private const val MAX_RESPONSE_CHARS = 1_000_000

    fun request(
        endpoint: String,
        apiKey: String,
        method: String = "POST",
        body: String? = null,
    ): String {
        if (apiKey.isBlank()) {
            throw AssistantException(
                "Missing Mistral credential",
                "Configura la chiave Mistral nella pagina Configurazione.",
            )
        }
        val connection = try {
            URL(MistralEndpoint.validate(endpoint)).openConnection() as HttpURLConnection
        } catch (error: AssistantException) {
            throw error
        } catch (_: Exception) {
            throw AssistantException("Invalid Mistral connection")
        }
        try {
            connection.requestMethod = method
            connection.connectTimeout = 10_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Authorization", "Bearer $apiKey")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-store")
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                val status = connection.responseCode
                connection.errorStream?.close()
                throw statusException(status)
            }
            return connection.inputStream.bufferedReader().use { it.readLimited() }
        } catch (error: AssistantException) {
            throw error
        } catch (_: Exception) {
            throw AssistantException("Mistral request failed")
        } finally {
            connection.disconnect()
        }
    }

    private fun statusException(status: Int): AssistantException = when (status) {
        HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN -> AssistantException(
            "Mistral authentication failed",
            "Chiave Mistral rifiutata. Controllala nella pagina Configurazione.",
        )
        400 -> AssistantException(
            "Mistral bad request",
            "Richiesta Mistral non valida. Controlla endpoint, modello e parametri.",
        )
        404 -> AssistantException(
            "Mistral endpoint or model not found",
            "Endpoint o modello non disponibile. Aggiorna l'elenco e verifica l'ID selezionato.",
        )
        422 -> AssistantException(
            "Mistral unprocessable request",
            "Il modello ha rifiutato la richiesta. Verifica ID e parametri.",
        )
        429 -> AssistantException(
            "Mistral rate limit",
            "Limite di utilizzo Mistral raggiunto. Riprova più tardi.",
        )
        else -> AssistantException(
            "Unexpected Mistral HTTP status: $status",
            "Mistral ha restituito l'errore HTTP $status.",
        )
    }

    private fun Reader.readLimited(): String {
        val result = StringBuilder()
        val buffer = CharArray(4_096)
        while (true) {
            val count = read(buffer)
            if (count < 0) {
                return result.toString()
            }
            if (result.length + count > MAX_RESPONSE_CHARS) {
                throw AssistantException("Mistral response too large")
            }
            result.append(buffer, 0, count)
        }
    }
}
