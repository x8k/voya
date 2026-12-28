package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Test

class MistralSettingsTest {
    @Test
    fun defaultsUseOfficialEndpointAndModel() {
        val settings = MistralSettings()

        assertEquals("https://api.mistral.ai/v1/chat/completions", settings.endpoint)
        assertEquals("ministral-3b-latest", settings.modelId)
    }
}
