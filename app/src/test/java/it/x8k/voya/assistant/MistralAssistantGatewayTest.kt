package it.x8k.voya.assistant

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import it.x8k.voya.core.AssistantContext
import it.x8k.voya.core.AssistantDirective
import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.MistralSettings
import it.x8k.voya.core.SignalLinkBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

class MistralAssistantGatewayTest {
    private var server: HttpServer? = null

    @After
    fun stopServer() {
        server?.stop(0)
    }

    @Test
    fun postsDirectMistralRequestAndParsesPhoneDirective() {
        var requestBody = ""
        var authorization = ""
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/v1/chat/completions") { exchange ->
            authorization = exchange.requestHeaders.getFirst("Authorization")
            requestBody = exchange.requestBody.bufferedReader().use { it.readText() }
            val function = JSONObject()
                .put("name", "dial_phone")
                .put("arguments", JSONObject().put("number", "+39 333 123 4567").toString())
            val message = JSONObject().put(
                "tool_calls",
                JSONArray().put(JSONObject().put("function", function)),
            )
            exchange.respond(200, mistralResponse(message).toString())
        }
        currentServer.start()
        val gateway = MistralAssistantGateway(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            MistralSettings.DEFAULT_MODEL_ID,
            "test-secret",
        )

        val directive = gateway.interpret(
            "chiama",
            AssistantContext(hasPendingNotification = true),
        )

        assertEquals(AssistantDirective.DialPhone("+393331234567"), directive)
        assertEquals("Bearer test-secret", authorization)
        val json = JSONObject(requestBody)
        assertEquals(MistralSettings.DEFAULT_MODEL_ID, json.getString("model"))
        assertEquals(512, json.getInt("max_tokens"))
        assertEquals(false, json.getBoolean("parallel_tool_calls"))
        assertEquals(2, json.getJSONArray("tools").length())
        val systemContent = json.getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(systemContent.contains("massimo 280 caratteri"))
        assertTrue(systemContent.contains("niente Markdown"))
        assertTrue(systemContent.contains("emoji"))
        val userContent = json.getJSONArray("messages").getJSONObject(1).getString("content")
        val context = JSONObject(userContent)
        assertEquals("chiama", context.getString("command"))
        assertEquals(true, context.getBoolean("has_pending_notification"))
        assertEquals(false, context.getBoolean("allow_notification_read"))
        assertEquals("it-IT", context.getString("locale"))
        assertFalse(userContent.contains("notification_text"))
    }

    @Test
    fun readToolIsOfferedOnlyInsideNotificationWindow() {
        val allowed = JSONObject(
            buildMistralRequest(
                "leggi",
                AssistantContext(hasPendingNotification = true, allowNotificationRead = true),
                MistralSettings.DEFAULT_MODEL_ID,
            ),
        )
        val denied = JSONObject(
            buildMistralRequest(
                "leggi",
                AssistantContext(hasPendingNotification = true),
                MistralSettings.DEFAULT_MODEL_ID,
            ),
        )

        assertEquals(3, allowed.getJSONArray("tools").length())
        assertEquals(2, denied.getJSONArray("tools").length())
        val allowedContext = JSONObject(
            allowed.getJSONArray("messages").getJSONObject(1).getString("content"),
        )
        assertEquals(true, allowedContext.getBoolean("allow_notification_read"))
    }

    @Test
    fun parsesReadAndSpeechDirectives() {
        val readFunction = JSONObject()
            .put("name", "read_latest_notification")
            .put("arguments", "{}")
        val readMessage = JSONObject().put(
            "tool_calls",
            JSONArray().put(JSONObject().put("function", readFunction)),
        )
        assertEquals(
            AssistantDirective.ReadLatestNotification,
            parseMistralResponse(
                mistralResponse(readMessage).toString(),
                AssistantContext(hasPendingNotification = true, allowNotificationRead = true),
            ),
        )
        assertEquals(
            AssistantDirective.Speak("Fatto"),
            parseMistralResponse(mistralResponse(JSONObject().put("content", "Fatto")).toString()),
        )
        val chunkedContent = JSONArray()
            .put(
                JSONObject()
                    .put("type", "thinking")
                    .put("thinking", JSONArray().put(JSONObject().put("text", "Ragionamento privato"))),
            )
            .put(JSONObject().put("type", "text").put("text", "Fatto."))
            .put(JSONObject().put("type", "tool_reference").put("text", "Non pronunciare"))
            .put(JSONObject().put("type", "text").put("text", "Procedo."))
        assertEquals(
            AssistantDirective.Speak("Fatto. Procedo."),
            parseMistralResponse(
                mistralResponse(JSONObject().put("content", chunkedContent)).toString(),
            ),
        )
    }

    @Test
    fun rejectsReadOutsideWindowAndInvalidDirectives() {
        val readFunction = JSONObject()
            .put("name", "read_latest_notification")
            .put("arguments", "{}")
        val readMessage = JSONObject().put(
            "tool_calls",
            JSONArray().put(JSONObject().put("function", readFunction)),
        )
        assertThrows(AssistantException::class.java) {
            parseMistralResponse(
                mistralResponse(readMessage).toString(),
                AssistantContext(hasPendingNotification = true),
            )
        }
        val invalidNumber = JSONObject()
            .put("name", "dial_phone")
            .put("arguments", JSONObject().put("number", "123").toString())
        val invalidMessage = JSONObject().put(
            "tool_calls",
            JSONArray().put(JSONObject().put("function", invalidNumber)),
        )
        assertThrows(AssistantException::class.java) {
            parseMistralResponse(mistralResponse(invalidMessage).toString())
        }
        assertThrows(AssistantException::class.java) {
            parseMistralResponse("""{"choices":[]}""")
        }
    }

    @Test
    fun rejectsLocalSignalNumber() {
        val function = JSONObject()
            .put("name", "open_signal_chat")
            .put("arguments", JSONObject().put("number", "02 1234 5678").toString())
        val message = JSONObject().put(
            "tool_calls",
            JSONArray().put(JSONObject().put("function", function)),
        )

        val error = assertThrows(AssistantException::class.java) {
            parseMistralResponse(mistralResponse(message).toString())
        }

        assertEquals(SignalLinkBuilder.INTERNATIONAL_NUMBER_MESSAGE, error.userMessage)
    }

    @Test
    fun validatesEndpointAndDerivesModelsEndpoint() {
        assertEquals(
            MistralSettings.DEFAULT_ENDPOINT,
            MistralEndpoint.validate(MistralSettings.DEFAULT_ENDPOINT),
        )
        assertEquals(
            "https://api.mistral.ai/v1/models",
            MistralEndpoint.modelsEndpoint(MistralSettings.DEFAULT_ENDPOINT),
        )
        assertThrows(AssistantException::class.java) {
            MistralEndpoint.validate("http://192.168.1.10:8080/v1/chat/completions")
        }
        assertThrows(AssistantException::class.java) {
            MistralEndpoint.validate("https://user:password@example.com/v1/chat/completions")
        }
        assertThrows(AssistantException::class.java) {
            MistralEndpoint.validate("https://example.com/v1/chat/completions?key=secret")
        }
    }

    @Test
    fun authenticationErrorDoesNotExposeCredential() {
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/v1/chat/completions") { exchange ->
            exchange.respond(401, """{"error":"invalid key"}""")
        }
        currentServer.start()
        val gateway = MistralAssistantGateway(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            MistralSettings.DEFAULT_MODEL_ID,
            "test-secret",
        )

        val error = assertThrows(AssistantException::class.java) {
            gateway.interpret("ciao", AssistantContext(hasPendingNotification = false))
        }

        assertTrue(error.userMessage.orEmpty().contains("Chiave Mistral"))
        assertFalse(error.message.orEmpty().contains("test-secret"))
        assertFalse(error.userMessage.orEmpty().contains("test-secret"))
    }

    private fun mistralResponse(message: JSONObject): JSONObject = JSONObject().put(
        "choices",
        JSONArray().put(JSONObject().put("message", message)),
    )

    private fun HttpExchange.respond(status: Int, payload: String) {
        val bytes = payload.toByteArray()
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }
}
