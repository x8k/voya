package it.x8k.voya.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import it.x8k.voya.assistant.MistralAssistantGateway
import it.x8k.voya.assistant.MistralRequestScope
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceProcessingHttpTest {
    @Test
    fun realGatewayOkHttpSecondAnswerAt37SurvivesProcessingBudget() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val serverExecutor = Executors.newCachedThreadPool()
        val worker = Executors.newSingleThreadExecutor()
        val secondStarted = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val calls = AtomicInteger(0)
        val secondBody = AtomicReference<String>()
        try {
            server.executor = serverExecutor
            server.createContext("/v1/chat/completions") { exchange ->
                val call = calls.incrementAndGet()
                val body = exchange.requestBody.bufferedReader().use { it.readText() }
                if (call == 1) {
                    exchange.respond(mistralResponse(phoneToolMessage()))
                } else {
                    secondBody.set(body)
                    secondStarted.countDown()
                    check(releaseSecond.await(5, TimeUnit.SECONDS))
                    exchange.respond(
                        mistralResponse(
                            JSONObject().put("content", "Risposta valida dopo fallback"),
                        ),
                    )
                }
            }
            server.start()
            val gateway = MistralAssistantGateway(
                "http://127.0.0.1:${server.address.port}/v1/chat/completions",
                MistralSettings.DEFAULT_MODEL_ID,
                "test-secret",
            )
            val provider = object : AssistantGatewayProvider {
                override fun newRequestScope(): AssistantRequestScope = MistralRequestScope()

                override fun get(): AssistantGateway = gateway
            }
            val policy = VoiceTimeoutPolicy(
                acquisitionMillis = 50L,
                ttsStartMillis = 200_000L,
                ttsCompletionMillis = 200_000L,
                remoteProcessingMillis = 90_000L,
            )
            val fixture = WatchdogFixture(
                ioExecutor = worker,
                policy = policy,
                providerOverride = provider,
            )

            fixture.controller.onTranscript("Che tempo fa a Milano")
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS))
            fixture.scheduler.advanceBy(35_000L)
            fixture.scheduler.advanceBy(2_000L)
            releaseSecond.countDown()
            worker.shutdown()

            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
            assertEquals(2, calls.get())
            assertEquals("none", JSONObject(secondBody.get()).getString("tool_choice"))
            assertEquals(
                listOf("Risposta valida dopo fallback"),
                fixture.output.requests.map { it.text },
            )
        } finally {
            releaseSecond.countDown()
            worker.shutdownNow()
            server.stop(0)
            serverExecutor.shutdownNow()
        }
    }

    @Test
    fun realOkHttpCallIsCancelledOnRemoteTimeout() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val serverExecutor = Executors.newCachedThreadPool()
        val worker = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger(0)
        try {
            server.executor = serverExecutor
            server.createContext("/v1/chat/completions") { exchange ->
                calls.incrementAndGet()
                exchange.requestBody.bufferedReader().use { it.readText() }
                entered.countDown()
                check(release.await(30, TimeUnit.SECONDS))
                exchange.respond(
                    mistralResponse(JSONObject().put("content", "risposta tardiva")),
                )
            }
            server.start()
            val gateway = MistralAssistantGateway(
                "http://127.0.0.1:${server.address.port}/v1/chat/completions",
                MistralSettings.DEFAULT_MODEL_ID,
                "test-secret",
            )
            val provider = object : AssistantGatewayProvider {
                override fun newRequestScope(): AssistantRequestScope = MistralRequestScope()

                override fun get(): AssistantGateway = gateway
            }
            val policy = VoiceTimeoutPolicy(
                acquisitionMillis = 50L,
                ttsStartMillis = 200_000L,
                ttsCompletionMillis = 200_000L,
                remoteProcessingMillis = 90_000L,
            )
            val fixture = WatchdogFixture(
                ioExecutor = worker,
                policy = policy,
                providerOverride = provider,
            )
            fixture.controller.onTranscript("stato")
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val timeout = fixture.scheduler.entry(fixture.policy.remoteProcessingMillis)

            fixture.scheduler.fire(timeout)
            worker.shutdown()

            // The server response is still blocked. Only real client cancellation can let the
            // gateway worker terminate before the finally block releases the exchange.
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
            assertEquals(1, calls.get())
            assertTrue(fixture.output.requests.none { it.text == "risposta tardiva" })
        } finally {
            release.countDown()
            worker.shutdownNow()
            server.stop(0)
            serverExecutor.shutdownNow()
        }
    }
}

private fun phoneToolMessage(): JSONObject {
    val function = JSONObject()
        .put("name", "dial_phone")
        .put("arguments", JSONObject().put("number", "+39 333 123 4567").toString())
    return JSONObject().put(
        "tool_calls",
        JSONArray().put(JSONObject().put("function", function)),
    )
}

private fun mistralResponse(message: JSONObject): String = JSONObject().put(
    "choices",
    JSONArray().put(JSONObject().put("message", message)),
).toString()

private fun HttpExchange.respond(payload: String) {
    val bytes = payload.toByteArray()
    sendResponseHeaders(200, bytes.size.toLong())
    responseBody.use { it.write(bytes) }
}
