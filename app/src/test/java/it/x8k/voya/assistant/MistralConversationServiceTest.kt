package it.x8k.voya.assistant

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.ConversationRole
import it.x8k.voya.core.ConversationTurn
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request

class MistralConversationServiceTest {
    private var server: HttpServer? = null

    @After
    fun stopServer() {
        server?.stop(0)
    }

    @Test
    fun postsDedicatedAgentConversationAndReadsStringOutput() {
        var calls = 0
        var method = ""
        var authorization = ""
        var requestBody = ""
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/") { exchange ->
            calls += 1
            method = exchange.requestMethod
            authorization = exchange.requestHeaders.getFirst("Authorization")
            requestBody = exchange.requestBody.bufferedReader().use { it.readText() }
            if (exchange.requestURI.path == "/v1/conversations") {
                exchange.respond(
                    200,
                    JSONObject()
                        .put("conversation_id", "conv_test")
                        .put(
                            "outputs",
                            JSONArray().put(
                                JSONObject()
                                    .put("type", "message.output")
                                    .put("role", "assistant")
                                    .put("content", " OK "),
                            ),
                        )
                        .toString(),
                )
            } else {
                exchange.respond(404, """{"error":"unexpected path"}""")
            }
        }
        currentServer.start()
        val service = MistralConversationService(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            "test-secret",
        )

        val text = service.ask("  ag_123  ", "  Test di connettività.  ")

        assertEquals("OK", text)
        assertEquals(1, calls)
        assertEquals("POST", method)
        assertEquals("Bearer test-secret", authorization)
        val request = JSONObject(requestBody)
        assertEquals("ag_123", request.getString("agent_id"))
        assertFalse(request.getBoolean("stream"))
        assertFalse(request.getBoolean("store"))
        assertFalse(request.has("model"))
        assertFalse(request.has("messages"))
        val input = request.getJSONArray("inputs").getJSONObject(0)
        assertEquals("entry", input.getString("object"))
        assertEquals("message.input", input.getString("type"))
        assertEquals("user", input.getString("role"))
        assertEquals("Test di connettività.", input.getString("content"))
        assertEquals(1, request.getJSONArray("inputs").length())
    }

    @Test
    fun runtimeSearchSendsPreviousTurnsThenCurrentQueryInOneExactRequest() {
        val paths = mutableListOf<String>()
        var requestBody = ""
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/") { exchange ->
            paths += exchange.requestURI.path
            requestBody = exchange.requestBody.bufferedReader().use { it.readText() }
            exchange.respond(
                200,
                JSONObject()
                    .put(
                        "outputs",
                        JSONArray().put(
                            JSONObject()
                                .put("type", "message.output")
                                .put("role", "assistant")
                                .put("content", "Risposta"),
                        ),
                    )
                    .toString(),
            )
        }
        currentServer.start()
        val service = MistralConversationService(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            "test-secret",
        )
        val history = listOf(
            ConversationTurn(ConversationRole.USER, "  prima domanda  "),
            ConversationTurn(ConversationRole.ASSISTANT, "  prima risposta  "),
            ConversationTurn(ConversationRole.USER, "seconda domanda"),
            ConversationTurn(ConversationRole.ASSISTANT, "seconda risposta"),
        )

        val text = service.search("  ag_123  ", "  nuova domanda  ", history)

        assertEquals("Risposta", text)
        assertEquals(listOf("/v1/conversations"), paths)
        val request = JSONObject(requestBody)
        assertEquals("ag_123", request.getString("agent_id"))
        assertFalse(request.getBoolean("stream"))
        assertFalse(request.getBoolean("store"))
        assertFalse(request.has("model"))
        assertFalse(request.has("messages"))
        assertFalse(request.has("conversation_id"))
        val inputs = request.getJSONArray("inputs")
        val expected = listOf(
            Triple("message.input", "user", "prima domanda"),
            Triple("message.output", "assistant", "prima risposta"),
            Triple("message.input", "user", "seconda domanda"),
            Triple("message.output", "assistant", "seconda risposta"),
            Triple("message.input", "user", "nuova domanda"),
        )
        assertEquals(expected.size, inputs.length())
        expected.forEachIndexed { index, expectedEntry ->
            val entry = inputs.getJSONObject(index)
            assertEquals("entry", entry.getString("object"))
            assertEquals(expectedEntry.first, entry.getString("type"))
            assertEquals(expectedEntry.second, entry.getString("role"))
            assertEquals(expectedEntry.third, entry.getString("content"))
        }
    }

    @Test
    fun readsOnlyAssistantTextChunksAndIgnoresToolAndReferenceContent() {
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/v1/conversations") { exchange ->
            val firstOutput = JSONObject()
                .put("type", "message.output")
                .put("role", "assistant")
                .put(
                    "content",
                    JSONArray()
                        .put(JSONObject().put("type", "thinking").put("thinking", "hidden"))
                        .put(JSONObject().put("type", "text").put("text", " First "))
                        .put(
                            JSONObject()
                                .put("type", "tool_reference")
                                .put("title", "hidden title")
                                .put("url", "https://example.invalid"),
                        )
                        .put(JSONObject().put("type", "reference").put("reference_ids", JSONArray().put(1)))
                        .put(JSONObject().put("type", "text").put("text", "second")),
                )
            val payload = JSONObject()
                .put(
                    "outputs",
                    JSONArray()
                        .put(JSONObject().put("type", "tool_execution").put("content", "hidden tool"))
                        .put(firstOutput)
                        .put(
                            JSONObject()
                                .put("type", "message.output")
                                .put("role", "assistant")
                                .put("content", "Third"),
                        ),
                )
                .toString()
            exchange.respond(200, payload)
        }
        currentServer.start()
        val service = MistralConversationService(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            "test-secret",
        )

        val text = service.ask("ag_123", "prompt")

        assertEquals("First second Third", text)
        assertFalse(text.contains("hidden"))
    }

    @Test
    fun blankOrInvalidAgentIdFailsLocallyWithZeroHttp() {
        var calls = 0
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/") { exchange ->
            calls += 1
            exchange.respond(200, "{}")
        }
        currentServer.start()
        val service = MistralConversationService(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            "test-secret",
        )

        val blankError = assertThrows(AssistantException::class.java) {
            service.ask("   ", "prompt")
        }
        val longError = assertThrows(AssistantException::class.java) {
            service.ask("x".repeat(201), "prompt")
        }

        val promptError = assertThrows(AssistantException::class.java) {
            service.ask("ag_123", "   ")
        }
        val runtimeBlankAgent = assertThrows(AssistantException::class.java) {
            service.search("   ", "query", emptyList())
        }
        val runtimeBlankQuery = assertThrows(AssistantException::class.java) {
            service.search("ag_123", "   ", emptyList())
        }
        val blankHistory = assertThrows(AssistantException::class.java) {
            service.search(
                "ag_123",
                "query",
                listOf(ConversationTurn(ConversationRole.ASSISTANT, "   ")),
            )
        }

        assertTrue(blankError.userMessage.orEmpty().contains("ID"))
        assertTrue(longError.userMessage.orEmpty().contains("200"))
        assertTrue(promptError.userMessage.orEmpty().contains("testo"))
        assertTrue(runtimeBlankAgent.userMessage.orEmpty().contains("ID"))
        assertTrue(runtimeBlankQuery.userMessage.orEmpty().contains("testo"))
        assertTrue(blankHistory.userMessage.orEmpty().contains("cronologia"))
        assertEquals(0, calls)
    }

    @Test
    fun rejectsMalformedEmptyEntriesOnlyAndToolOnlyResponses() {
        val payloads = listOf(
            "not-json",
            "{}",
            """{"outputs":[]}""",
            """{"entries":[{"type":"message.output","content":"OK"}]}""",
            """{"outputs":[{"type":"tool_execution","content":"hidden"}]}""",
            """{"outputs":[{"type":"message.output","role":"assistant","content":[{"type":"tool_reference","title":"hidden"}]}]}""",
            """{"outputs":[{"type":"message.output","role":"assistant","content":""}]}""",
            """{"outputs":[{"type":"message.output","content":"OK"}]}""",
            """{"outputs":[{"type":"message.output","role":"user","content":"OK"}]}""",
        )
        var calls = 0
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/v1/conversations") { exchange ->
            val payload = payloads[calls]
            calls += 1
            exchange.respond(200, payload)
        }
        currentServer.start()
        val service = MistralConversationService(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            "test-secret",
        )

        payloads.indices.forEach {
            val error = assertThrows(AssistantException::class.java) {
                service.ask("ag_123", "prompt")
            }
            assertTrue(error.userMessage.orEmpty().contains("risposta testuale valida"))
        }
        assertEquals(payloads.size, calls)
    }

    @Test
    fun httpErrorHasNoChatOrAgentManagementFallbackAndDoesNotLeakToken() {
        val paths = mutableListOf<String>()
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/") { exchange ->
            paths += exchange.requestURI.path
            exchange.respond(404, """{"error":"missing"}""")
        }
        currentServer.start()
        val service = MistralConversationService(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            "test-secret",
        )

        val error = assertThrows(AssistantException::class.java) {
            service.ask("ag_missing", "prompt")
        }

        assertEquals(listOf("/v1/conversations"), paths)
        assertTrue(error.userMessage.orEmpty().contains("agent"))
        assertFalse(error.message.orEmpty().contains("test-secret"))
        assertFalse(error.userMessage.orEmpty().contains("test-secret"))
    }

    @Test
    fun cancellationAfterLastCheckBeforeExecutePreventsConnect() {
        ServerSocket().use { rawServer ->
            rawServer.bind(InetSocketAddress("127.0.0.1", 0))
            val connectAttempts = AtomicInteger()
            val client = OkHttpClient.Builder()
                .followRedirects(false)
                .retryOnConnectionFailure(false)
                .eventListener(
                    object : EventListener() {
                        override fun connectStart(
                            call: Call,
                            inetSocketAddress: InetSocketAddress,
                            proxy: Proxy,
                        ) {
                            connectAttempts.incrementAndGet()
                        }
                    },
                )
                .build()
            val realCall = client.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:${rawServer.localPort}/v1/conversations")
                    .get()
                    .build(),
            )
            val scope = MistralRequestScope()
            val call = object : MistralCall {
                override fun execute(): MistralCallResponse {
                    scope.cancel()
                    val response = realCall.execute()
                    return object : MistralCallResponse {
                        override val code: Int = response.code
                        override val body = response.body?.charStream() ?: StringReader("")
                        override fun close() = response.close()
                    }
                }

                override fun cancel() {
                    realCall.cancel()
                }
            }

            assertThrows(Exception::class.java) {
                scope.runCall(call) { "unexpected" }
            }

            var acceptedConnections = 0
            rawServer.soTimeout = 200
            try {
                while (true) {
                    rawServer.accept().use { acceptedConnections += 1 }
                }
            } catch (_: SocketTimeoutException) {
            }
            assertEquals(0, connectAttempts.get())
            assertEquals(0, acceptedConnections)
        }
    }

    @Test
    fun conflictAllowsExactlyOnePost() {
        assertSinglePostForError(409)
    }

    @Test
    fun serviceUnavailableRetryAfterZeroAllowsExactlyOnePost() {
        assertSinglePostForError(503, "0")
    }

    @Test
    fun redirectIsRejectedWithoutContactingTarget() {
        var targetCalls = 0
        val target = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        target.createContext("/") { exchange ->
            targetCalls += 1
            exchange.respond(200, "{}")
        }
        target.start()
        try {
            var sourceCalls = 0
            val source = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server = source
            source.createContext("/v1/conversations") { exchange ->
                sourceCalls += 1
                exchange.requestBody.bufferedReader().use { it.readText() }
                exchange.responseHeaders.add(
                    "Location",
                    "http://127.0.0.1:${target.address.port}/v1/conversations",
                )
                exchange.respond(307, "")
            }
            source.start()
            val service = MistralConversationService(
                "http://127.0.0.1:${source.address.port}/v1/chat/completions",
                "test-secret",
            )

            assertThrows(AssistantException::class.java) {
                service.ask("ag_123", "prompt")
            }

            assertEquals(1, sourceCalls)
            assertEquals(0, targetCalls)
        } finally {
            target.stop(0)
        }
    }

    @Test
    fun cancelledScopePreventsHttp() {
        var calls = 0
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/") { exchange ->
            calls += 1
            exchange.respond(200, "{}")
        }
        currentServer.start()
        val service = MistralConversationService(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            "test-secret",
        )
        val scope = MistralRequestScope()
        scope.cancel()

        assertThrows(AssistantException::class.java) {
            scope.run { service.ask("ag_123", "prompt") }
        }

        assertEquals(0, calls)
    }

    @Test
    fun cancelSuppressesBlockedResponse() {
        val requestEntered = CountDownLatch(1)
        val releaseResponse = CountDownLatch(1)
        var calls = 0
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        currentServer.createContext("/v1/conversations") { exchange ->
            calls += 1
            exchange.requestBody.bufferedReader().use { it.readText() }
            requestEntered.countDown()
            releaseResponse.await(5, TimeUnit.SECONDS)
            exchange.respond(
                200,
                JSONObject()
                    .put(
                        "outputs",
                        JSONArray().put(
                            JSONObject()
                                .put("type", "message.output")
                                .put("role", "assistant")
                                .put("content", "OK"),
                        ),
                    )
                    .toString(),
            )
        }
        currentServer.start()
        val service = MistralConversationService(
            "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
            "test-secret",
        )
        val scope = MistralRequestScope()
        val result = AtomicReference<String?>()
        val error = AtomicReference<Throwable?>()
        val caller = thread {
            try {
                result.set(scope.run { service.ask("ag_123", "prompt") })
            } catch (throwable: Throwable) {
                error.set(throwable)
            }
        }
        check(requestEntered.await(5, TimeUnit.SECONDS))

        scope.cancel()
        releaseResponse.countDown()
        caller.join(5_000)

        assertFalse(caller.isAlive)
        assertEquals(1, calls)
        assertEquals(null, result.get())
        assertEquals("Mistral request cancelled", error.get()?.message)
    }

    private fun assertSinglePostForError(status: Int, retryAfter: String? = null) {
        var calls = 0
        val currentServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = currentServer
        try {
            currentServer.createContext("/v1/conversations") { exchange ->
                calls += 1
                exchange.requestBody.bufferedReader().use { it.readText() }
                if (retryAfter != null) {
                    exchange.responseHeaders.add("Retry-After", retryAfter)
                }
                exchange.respond(status, """{"error":"test"}""")
            }
            currentServer.start()
            val service = MistralConversationService(
                "http://127.0.0.1:${currentServer.address.port}/v1/chat/completions",
                "test-secret",
            )

            assertThrows(AssistantException::class.java) {
                service.ask("ag_123", "prompt")
            }

            assertEquals(1, calls)
        } finally {
            currentServer.stop(0)
            server = null
        }
    }

    private fun HttpExchange.respond(status: Int, payload: String) {
        val bytes = payload.toByteArray()
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }
}
