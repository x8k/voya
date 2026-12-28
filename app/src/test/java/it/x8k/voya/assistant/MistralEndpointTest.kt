package it.x8k.voya.assistant

import it.x8k.voya.core.AssistantException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MistralEndpointTest {
    @Test
    fun acceptsHttpsAndTrimsWhitespace() {
        assertEquals(
            "https://api.mistral.ai/v1/chat/completions",
            MistralEndpoint.validate("  https://api.mistral.ai/v1/chat/completions  "),
        )
    }

    @Test
    fun acceptsHttpOnlyOnLoopback() {
        assertEquals(
            "http://127.0.0.1:8080/v1/chat/completions",
            MistralEndpoint.validate("http://127.0.0.1:8080/v1/chat/completions"),
        )
        assertThrows(AssistantException::class.java) {
            MistralEndpoint.validate("http://api.mistral.ai/v1/chat/completions")
        }
    }

    @Test
    fun rejectsCredentialsQueryFragmentAndInvalidUrls() {
        listOf(
            "https://user:secret@api.mistral.ai/v1/chat/completions",
            "https://api.mistral.ai/v1/chat/completions?key=secret",
            "https://api.mistral.ai/v1/chat/completions#fragment",
            "not-a-url",
            "",
        ).forEach { endpoint ->
            assertThrows("Endpoint accepted: $endpoint", AssistantException::class.java) {
                MistralEndpoint.validate(endpoint)
            }
        }
    }

    @Test
    fun mapsChatEndpointToModelsAndRejectsUnexpectedPaths() {
        assertEquals(
            "https://api.mistral.ai/v1/models",
            MistralEndpoint.modelsEndpoint("https://api.mistral.ai/v1/chat/completions"),
        )
        assertThrows(AssistantException::class.java) {
            MistralEndpoint.modelsEndpoint("https://api.mistral.ai/v1/other")
        }
    }
}
