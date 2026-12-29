package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import java.io.IOException
import java.io.Reader
import java.io.StringReader
import java.net.HttpURLConnection
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

internal object MistralHttp {
    private const val MAX_RESPONSE_CHARS = 1_000_000
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    fun request(
        endpoint: String,
        apiKey: String,
        method: String = "POST",
        body: String? = null,
    ): String {
        val scope = MistralRequestScope.current()
        scope?.checkActive()
        if (apiKey.isBlank()) {
            throw AssistantException(
                "Missing Mistral credential",
                "Configura la chiave Mistral nella pagina Configurazione.",
            )
        }
        val call = try {
            OkHttpMistralCall(client, buildRequest(endpoint, apiKey, method, body))
        } catch (error: AssistantException) {
            throw error
        } catch (_: Exception) {
            throw AssistantException("Invalid Mistral connection")
        }
        val handleResponse: (MistralCallResponse) -> String = { response ->
            if (response.code != HttpURLConnection.HTTP_OK) {
                throw statusException(response.code)
            }
            val result = response.body.readLimited()
            scope?.checkActive()
            result
        }
        try {
            return if (scope != null) {
                scope.runCall(call, handleResponse)
            } else {
                call.execute().use(handleResponse)
            }
        } catch (error: AssistantException) {
            throw error
        } catch (_: Exception) {
            scope?.checkActive()
            throw AssistantException("Mistral request failed")
        }
    }

    private fun buildRequest(
        endpoint: String,
        apiKey: String,
        method: String,
        body: String?,
    ): Request {
        val builder = Request.Builder()
            .url(MistralEndpoint.validate(endpoint))
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
        when (method) {
            "GET" -> {
                if (body != null) {
                    throw AssistantException("Unsupported Mistral GET body")
                }
                builder.get()
            }
            "POST" -> builder.post(body.orEmpty().toRequestBody(JSON_MEDIA_TYPE))
            else -> throw AssistantException("Unsupported Mistral method: $method")
        }
        return builder.build()
    }

    private fun statusException(status: Int): AssistantException = when (status) {
        HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN -> AssistantException(
            "Mistral authentication failed",
            "Chiave Mistral rifiutata. Controllala nella pagina Configurazione.",
        )
        400 -> AssistantException(
            "Mistral bad request",
            "Richiesta Mistral non valida. Controlla endpoint, modello o agent e parametri.",
        )
        404 -> AssistantException(
            "Mistral endpoint, model or agent not found",
            "Endpoint, modello o agent non disponibile. Verifica URL e ID configurati.",
        )
        422 -> AssistantException(
            "Mistral unprocessable request",
            "La richiesta è stata rifiutata. Verifica modello o agent, ID e parametri.",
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

private class SingleExchangeInterceptor : Interceptor {
    private val exchanged = AtomicBoolean(false)

    override fun intercept(chain: Interceptor.Chain): Response {
        if (!exchanged.compareAndSet(false, true)) {
            throw IOException("Mistral HTTP follow-up request blocked")
        }
        return chain.proceed(chain.request())
    }
}

private class OkHttpMistralCall(
    client: OkHttpClient,
    request: Request,
) : MistralCall {
    private val call = client.newBuilder()
        .addNetworkInterceptor(SingleExchangeInterceptor())
        .build()
        .newCall(request)

    override fun execute(): MistralCallResponse = OkHttpMistralCallResponse(call.execute())

    override fun cancel() {
        call.cancel()
    }
}

private class OkHttpMistralCallResponse(
    private val response: Response,
) : MistralCallResponse {
    override val code: Int = response.code
    override val body: Reader = response.body?.charStream() ?: StringReader("")

    override fun close() {
        response.close()
    }
}
