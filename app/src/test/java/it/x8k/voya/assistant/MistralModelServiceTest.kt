package it.x8k.voya.assistant

import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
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
}
