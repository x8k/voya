package it.x8k.brezza.assistant

import com.sun.net.httpserver.HttpServer
import it.x8k.brezza.core.AssistantContext
import it.x8k.brezza.core.AssistantDirective
import it.x8k.brezza.core.AssistantException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetSocketAddress

class HttpAssistantGatewayTest {
    private var server: HttpServer? = null

    @After
    fun stopServer() {
        server?.stop(0)
    }

    @Test
    fun postsCommandAndParsesPhoneDirective() {
        var requestBody = ""
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/v1/assistant/interpret") { exchange ->
            requestBody = exchange.requestBody.bufferedReader().use { it.readText() }
            val response = """{"type":"dial_phone","number":"+39 333 123 4567"}"""
            val bytes = response.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        currentServer.start()
        val gateway = HttpAssistantGateway("http://127.0.0.1:${currentServer.address.port}")

        val directive = gateway.interpret(
            "chiama",
            AssistantContext(hasPendingNotification = true),
        )

        assertEquals(AssistantDirective.DialPhone("+393331234567"), directive)
        val json = JSONObject(requestBody)
        assertEquals("chiama", json.getString("command"))
        assertEquals(true, json.getJSONObject("context").getBoolean("has_pending_notification"))
        assertEquals("it-IT", json.getJSONObject("context").getString("locale"))
    }

    @Test
    fun parsesReadAndSpeechDirectives() {
        assertEquals(
            AssistantDirective.ReadLatestNotification,
            parseDirective("""{"type":"read_latest_notification"}"""),
        )
        assertEquals(
            AssistantDirective.Speak("Fatto"),
            parseDirective("""{"type":"speak","text":"Fatto"}"""),
        )
    }

    @Test
    fun rejectsInvalidDirectivesAndNumbers() {
        assertThrows(AssistantException::class.java) {
            parseDirective("""{"type":"dial_phone","number":"123"}""")
        }
        assertThrows(AssistantException::class.java) {
            parseDirective("""{"type":"unknown"}""")
        }
    }

    @Test
    fun allowsHttpsAndLoopbackHttpOnly() {
        assertEquals(
            "https://example.com/base/v1/assistant/interpret",
            assistantEndpoint("https://example.com/base/"),
        )
        assertEquals(
            "http://127.0.0.1:8080/v1/assistant/interpret",
            assistantEndpoint("http://127.0.0.1:8080"),
        )
        assertThrows(AssistantException::class.java) {
            assistantEndpoint("http://192.168.1.10:8080")
        }
    }
}
