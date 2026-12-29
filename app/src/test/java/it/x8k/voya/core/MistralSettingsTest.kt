package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MistralSettingsTest {
    @Test
    fun defaultsUseOfficialEndpointModelAndBlankAgent() {
        val settings = MistralSettings()

        assertEquals("https://api.mistral.ai/v1/chat/completions", settings.endpoint)
        assertEquals("ministral-3b-latest", settings.modelId)
        assertEquals("", settings.websearchAgentId)
    }

    @Test
    fun agentIdNormalizationTrimsAndAcceptsExactLimit() {
        val exactLimit = "x".repeat(MistralSettings.MAX_WEBSEARCH_AGENT_ID_LENGTH)

        assertEquals("ag_123", MistralSettings.normalizeWebsearchAgentId("  ag_123  "))
        assertEquals(exactLimit, MistralSettings.normalizeWebsearchAgentId("  $exactLimit  "))
        assertEquals("", MistralSettings.normalizeWebsearchAgentId("   "))
    }

    @Test
    fun agentIdNormalizationRejectsOverLimit() {
        assertThrows(AssistantException::class.java) {
            MistralSettings.normalizeWebsearchAgentId(
                "x".repeat(MistralSettings.MAX_WEBSEARCH_AGENT_ID_LENGTH + 1),
            )
        }
    }
}
