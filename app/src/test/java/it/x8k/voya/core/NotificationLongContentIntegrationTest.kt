package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationLongContentIntegrationTest {
    @Test
    fun longContentIsFullySpokenBeforeMarking() {
        val store = InMemoryPendingNotificationStore()
        val output = FakeSpeechOutput()
        val processor = LocalNotificationCommandProcessor(store, output)
        val text = "x".repeat(5_000)
        store.save(notification(text))

        val plan = processor.readNotification("email")
        assertTrue(plan.utterances.size > 1)
        assertTrue(plan.utterances.joinToString("").contains(text))

        processor.execute(plan, markRead = store::markRead)
        plan.utterances.forEach { output.completeLast(SpeechResult.DONE) }

        assertTrue(output.spoken().joinToString("").contains(text))
        assertTrue(store.latest()?.read == true)
    }

    @Test
    fun suffixOnlyUpdateDuringPlaybackStaysCompleteAndCannotBeMarkedByOldPlan() {
        val store = InMemoryPendingNotificationStore()
        val output = FakeSpeechOutput()
        val processor = LocalNotificationCommandProcessor(store, output)
        val initialText = "x".repeat(5_000)
        store.save(notification(initialText))
        val plan = processor.readNotification("email")
        assertTrue(plan.utterances.size > 1)
        val oldVersion = store.latest()!!.version
        val updatedText = initialText + " suffix"

        processor.execute(plan, markRead = store::markRead)
        output.completeLast(SpeechResult.DONE)
        store.save(notification(updatedText))
        plan.utterances.drop(1).forEach { output.completeLast(SpeechResult.DONE) }

        assertEquals(updatedText, store.latest()?.notification?.text)
        assertTrue(store.latest()!!.version > oldVersion)
        assertFalse(store.latest()?.read == true)
    }

    private fun notification(text: String) = IncomingNotification(
        id = "stable-id",
        packageName = "example.app",
        appLabel = "Email",
        title = "Title",
        text = text,
        postedAt = 1L,
    )

    private class FakeSpeechOutput : SpeechOutput {
        data class Request(val text: String, val onComplete: (SpeechResult) -> Unit)

        private val requests = mutableListOf<Request>()

        override fun speak(text: String) {
            requests += Request(text) {}
        }

        override fun speakChecked(
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            requests += Request(text, onComplete)
            onStart()
        }

        fun spoken(): List<String> = requests.map(Request::text)

        fun completeLast(result: SpeechResult) {
            requests.last().onComplete(result)
        }
    }
}
