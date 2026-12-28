package it.x8k.brezza.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MistralSettingsTest {
    @Test
    fun defaultsUseOfficialEndpointCheapestModelAndLiveMode() {
        val settings = MistralSettings()

        assertEquals("https://api.mistral.ai/v1/chat/completions", settings.endpoint)
        assertEquals("ministral-3b-latest", settings.modelId)
        assertFalse(settings.demoMode)
    }
}
