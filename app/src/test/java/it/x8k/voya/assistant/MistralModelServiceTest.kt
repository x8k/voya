package it.x8k.voya.assistant

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import it.x8k.voya.core.AssistantException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

class MistralModelServiceTest {
    private var server: HttpServer? = null

    @After
    fun stopServer() {
        server?.stop(0)
    }

    @Test
    fun getsModelsWithBearerCredential() {
        var method = ""
        var authorization = ""
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/v1/models") { exchange ->
            method = exchange.requestMethod
            authorization = exchange.requestHeaders.getFirst("Authorization")
            val model = JSONObject()
                .put("id", "chat-model")
                .put(
                    "capabilities",
                    JSONObject()
                        .put("completion_chat", true)
                        .put("function_calling", true),
                )
            val payload = JSONObject().put("data", JSONArray().put(model)).toString()
            val bytes = payload.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        currentServer.start()
        val service = MistralModelService(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            "test-secret",
        )

        val models = service.list()

        assertEquals("GET", method)
        assertEquals("Bearer test-secret", authorization)
        assertEquals(listOf("chat-model"), models.map { it.id })
        assertEquals(1, service.testCredential())
    }

    @Test
    fun testsSelectedModelWithChatCompletion() {
        var method = ""
        var authorization = ""
        var requestBody = ""
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/v1/chat/completions") { exchange ->
            method = exchange.requestMethod
            authorization = exchange.requestHeaders.getFirst("Authorization")
            requestBody = exchange.requestBody.bufferedReader().use { it.readText() }
            exchange.respond(
                200,
                JSONObject().put(
                    "choices",
                    JSONArray().put(
                        JSONObject().put(
                            "message",
                            JSONObject().put(
                                "content",
                                JSONArray()
                                    .put(JSONObject().put("type", "thinking").put("thinking", "non letto"))
                                    .put(JSONObject().put("type", "text").put("text", "OK")),
                            ),
                        ),
                    ),
                ).toString(),
            )
        }
        currentServer.start()
        val service = MistralModelService(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            "test-secret",
        )

        service.testModel("  mistral-5-nano  ")

        assertEquals("POST", method)
        assertEquals("Bearer test-secret", authorization)
        val request = JSONObject(requestBody)
        assertEquals("mistral-5-nano", request.getString("model"))
        assertEquals(32, request.getInt("max_tokens"))
        assertFalse(request.has("temperature"))
        assertFalse(request.has("tools"))
        assertEquals(
            "Test di connettività. Rispondi soltanto OK.",
            request.getJSONArray("messages").getJSONObject(0).getString("content"),
        )
    }

    @Test
    fun acceptsReasoningOnlyResponseWhenGenerationReachesTokenLimit() {
        var calls = 0
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/v1/chat/completions") { exchange ->
            calls += 1
            val thinking = JSONObject()
                .put("type", "thinking")
                .put(
                    "thinking",
                    JSONArray().put(
                        JSONObject().put("type", "text").put("text", "Reasoning non letto"),
                    ),
                )
            val message = JSONObject().put("content", JSONArray().put(thinking))
            val choice = JSONObject()
                .put("finish_reason", "length")
                .put("message", message)
            exchange.respond(
                200,
                JSONObject().put("choices", JSONArray().put(choice)).toString(),
            )
        }
        currentServer.start()
        val service = MistralModelService(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            "test-secret",
        )

        service.testModel("mistral-5-flash")

        assertEquals(1, calls)
    }

    @Test
    fun rejectsChatResponseWithoutContent() {
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/v1/chat/completions") { exchange ->
            exchange.respond(
                200,
                JSONObject().put(
                    "choices",
                    JSONArray().put(
                        JSONObject().put("message", JSONObject().put("content", "")),
                    ),
                ).toString(),
            )
        }
        currentServer.start()
        val service = MistralModelService(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            "test-secret",
        )

        val error = assertThrows(AssistantException::class.java) {
            service.testModel("mistral-5-flash")
        }

        assertTrue(error.userMessage.orEmpty().contains("mistral-5-flash"))
        assertTrue(error.userMessage.orEmpty().contains("contenuto valido"))
    }

    @Test
    fun modelHttpErrorIdentifiesTheSelectedModelWithoutExposingToken() {
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/v1/chat/completions") { exchange ->
            exchange.respond(404, """{"error":"model not found"}""")
        }
        currentServer.start()
        val service = MistralModelService(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            "test-secret",
        )

        val error = assertThrows(AssistantException::class.java) {
            service.testModel("modello-inesistente")
        }

        assertTrue(error.userMessage.orEmpty().contains("modello-inesistente"))
        assertFalse(error.message.orEmpty().contains("test-secret"))
        assertFalse(error.userMessage.orEmpty().contains("test-secret"))
    }

    @Test
    fun serviceUnavailableRetryAfterZeroAllowsExactlyOneGet() {
        var calls = 0
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/v1/models") { exchange ->
            calls += 1
            exchange.responseHeaders.add("Retry-After", "0")
            exchange.respond(503, """{"error":"unavailable"}""")
        }
        currentServer.start()
        val service = MistralModelService(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            "test-secret",
        )

        assertThrows(AssistantException::class.java) {
            service.list()
        }

        assertEquals(1, calls)
    }

    private fun HttpExchange.respond(status: Int, payload: String) {
        val bytes = payload.toByteArray()
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }
}
