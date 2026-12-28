package it.x8k.brezza.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantContractTest {
    @Test
    fun acceptsSystemAssistantActivations() {
        assertTrue(AssistantContract.isActivationAction(AssistantContract.ACTION_ASSIST))
        assertTrue(AssistantContract.isActivationAction(AssistantContract.ACTION_VOICE_COMMAND))
    }

    @Test
    fun rejectsUnrelatedAndMissingActions() {
        assertFalse(AssistantContract.isActivationAction("android.intent.action.MAIN"))
        assertFalse(AssistantContract.isActivationAction(null))
    }
}
