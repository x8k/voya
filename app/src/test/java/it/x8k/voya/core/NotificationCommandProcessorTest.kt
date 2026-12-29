package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationCommandProcessorTest {
    private val store = InMemoryPendingNotificationStore()
    private val output = FakeSpeechOutput()
    private val readEvents = mutableListOf<StoredNotification>()
    private val processor = LocalNotificationCommandProcessor(
        store = store,
        output = output,
        onRead = readEvents::add,
    )

    @Test
    fun emptyActiveListHasSpokenFeedbackAndNoReadMarking() {
        val plan = processor.activeNotifications()
        val results = mutableListOf<SpeechResult>()

        processor.execute(plan, markRead = { error("Non deve marcare") }, onComplete = results::add)
        output.completeLast(SpeechResult.DONE)

        assertEquals(listOf(LocalNotificationCommandProcessor.EMPTY_MESSAGE), plan.utterances)
        assertEquals(listOf(SpeechResult.DONE), results)
        assertTrue(readEvents.isEmpty())
    }

    @Test
    fun activeListSpeaksThreeSummariesSequentiallyWithoutMarkingRead() {
        (1..4).forEach { store.save(notification("id$it", title = "Title$it")) }
        val plan = processor.activeNotifications()
        val results = mutableListOf<SpeechResult>()

        processor.execute(plan, markRead = { error("Non deve marcare") }, onComplete = results::add)
        plan.utterances.forEach { output.completeLast(SpeechResult.DONE) }

        assertEquals(3, plan.utterances.size)
        assertEquals(plan.utterances, output.texts())
        assertEquals(listOf(SpeechResult.DONE), results)
        assertTrue(store.active().none { it.read })
        assertTrue(readEvents.isEmpty())
    }

    @Test
    fun uniqueContentMarksOnlyAfterFinalNaturalDone() {
        store.save(notification("id", text = (1..80).joinToString(" ") { "parola$it" }))
        val plan = processor.readNotification("email")
        val results = mutableListOf<SpeechResult>()
        assertTrue(plan.utterances.size > 1)

        processor.execute(plan, markRead = store::markRead, onComplete = results::add)
        plan.utterances.forEachIndexed { index, _ ->
            assertEquals(index + 1, output.requests.size)
            output.completeLast(SpeechResult.DONE)
            if (index < plan.utterances.lastIndex) {
                assertTrue(readEvents.isEmpty())
                assertFalse(store.latest()?.read == true)
            }
        }

        assertEquals(listOf(SpeechResult.DONE), results)
        assertTrue(store.latest()?.read == true)
        assertEquals(1, readEvents.size)
    }

    @Test
    fun errorAndStopNeverMarkRead() {
        SpeechResult.values().filter { it != SpeechResult.DONE }.forEach { result ->
            val store = InMemoryPendingNotificationStore()
            val output = FakeSpeechOutput()
            val processor = LocalNotificationCommandProcessor(store, output)
            store.save(notification("id", text = (1..80).joinToString(" ") { "parola$it" }))
            val plan = processor.readNotification("email")
            val results = mutableListOf<SpeechResult>()

            processor.execute(plan, markRead = store::markRead, onComplete = results::add)
            output.completeLast(result)

            assertEquals(listOf(result), results)
            assertEquals(1, output.requests.size)
            assertFalse(store.latest()?.read == true)
        }
    }

    @Test
    fun staleSessionMarkCallbackPreventsReadEvent() {
        store.save(notification("id"))
        val plan = processor.readNotification("email")

        processor.execute(plan, markRead = { false })
        output.completeLast(SpeechResult.DONE)

        assertFalse(store.latest()?.read == true)
        assertTrue(readEvents.isEmpty())
    }

    @Test
    fun updateAfterPlanningInvalidatesFinalMark() {
        store.save(notification("id"))
        val plan = processor.readNotification("email")
        store.save(notification("id", text = "Updated"))

        processor.execute(plan, markRead = store::markRead)
        output.completeLast(SpeechResult.DONE)

        assertFalse(store.latest()?.read == true)
        assertTrue(readEvents.isEmpty())
    }

    @Test
    fun cancellationInvalidatesPendingChunksAndLateDone() {
        store.save(notification("id", text = (1..80).joinToString(" ") { "parola$it" }))
        val plan = processor.readNotification("email")
        processor.execute(plan, markRead = store::markRead)

        processor.cancelPending()
        output.completeLast(SpeechResult.DONE)

        assertEquals(1, output.requests.size)
        assertFalse(store.latest()?.read == true)
        assertTrue(readEvents.isEmpty())
    }

    @Test
    fun incompleteContentUsesTerminalFeedbackAndNeverMarksRead() {
        val raw = "[[x](u)](u) Hello, +39 333." + " A".repeat(50_000)
        store.save(notification("id", text = raw))

        val plan = processor.readNotification("email")

        assertTrue(plan.requireFreshPtt)
        assertEquals(null, plan.match)
        assertEquals(
            listOf(LocalNotificationCommandProcessor.UNREADABLE_TERMINAL_MESSAGE),
            plan.utterances,
        )
        processor.execute(plan, markRead = store::markRead)
        output.completeLast(SpeechResult.DONE)

        assertEquals(plan.utterances, output.texts())
        assertFalse(store.latest()?.read == true)
        assertTrue(readEvents.isEmpty())
    }

    @Test
    fun crossFieldMarkupCannotDeleteContentOrMarkEarly() {
        store.save(notification("id", appLabel = "A", title = "<", text = "B>"))

        val plan = processor.readNotification("example app")

        assertFalse(plan.requireFreshPtt)
        assertTrue(plan.match != null)
        assertEquals("A. <. B>", plan.utterances.joinToString(" "))
        processor.execute(plan, markRead = store::markRead)
        plan.utterances.forEachIndexed { index, _ ->
            if (index < plan.utterances.lastIndex) {
                assertFalse(store.latest()?.read == true)
            }
            output.completeLast(SpeechResult.DONE)
        }

        assertTrue(store.latest()?.read == true)
        assertEquals(1, readEvents.size)
    }

    @Test
    fun unicodeNumericCategoriesCanBeReadAndMarked() {
        listOf("²", "Ⅳ").forEach { value ->
            val store = InMemoryPendingNotificationStore()
            val output = FakeSpeechOutput()
            val readEvents = mutableListOf<StoredNotification>()
            val processor = LocalNotificationCommandProcessor(
                store = store,
                output = output,
                onRead = readEvents::add,
            )
            store.save(notification("id", appLabel = value, title = "", text = value))

            val plan = processor.readNotification("example app")

            assertFalse(plan.requireFreshPtt)
            assertTrue(plan.match != null)
            assertEquals(listOf(value), plan.utterances)
            processor.execute(plan, markRead = store::markRead)
            output.completeLast(SpeechResult.DONE)

            assertEquals(plan.utterances, output.texts())
            assertTrue(store.latest()?.read == true)
            assertEquals(1, readEvents.size)
        }
    }

    @Test
    fun lossyUniqueContentUsesTerminalFeedbackAndNeverMarksRead() {
        listOf(
            Triple("**", "✅", ":)"),
            Triple("✅", "", "✅"),
            Triple("A", "", "<\uD801>"),
        ).forEach { (appLabel, title, text) ->
            val store = InMemoryPendingNotificationStore()
            val output = FakeSpeechOutput()
            val readEvents = mutableListOf<StoredNotification>()
            val processor = LocalNotificationCommandProcessor(
                store = store,
                output = output,
                onRead = readEvents::add,
            )
            store.save(notification("id", appLabel = appLabel, title = title, text = text))

            val plan = processor.readNotification("example app")

            assertTrue(plan.requireFreshPtt)
            assertEquals(null, plan.match)
            assertEquals(
                listOf(LocalNotificationCommandProcessor.UNREADABLE_TERMINAL_MESSAGE),
                plan.utterances,
            )
            processor.execute(plan, markRead = store::markRead)
            output.completeLast(SpeechResult.DONE)

            assertEquals(plan.utterances, output.texts())
            assertFalse(store.latest()?.read == true)
            assertTrue(readEvents.isEmpty())
        }
    }

    @Test
    fun missingAmbiguousAndInvalidQueriesRequireFreshPtt() {
        store.save(notification("first", appLabel = "Signal"))
        store.save(notification("second", appLabel = "Signal"))

        val missing = processor.readNotification("missing")
        val ambiguous = processor.readNotification("signal")
        val invalid = processor.invalidNotification()

        listOf(missing, ambiguous, invalid).forEach { plan ->
            assertTrue(plan.requireFreshPtt)
            assertEquals(
                listOf(LocalNotificationCommandProcessor.TERMINAL_MESSAGE),
                plan.utterances,
            )
            assertEquals(null, plan.match)
        }
    }

    private fun notification(
        id: String,
        appLabel: String = "Email",
        title: String = "Title",
        text: String = "Text",
    ) = IncomingNotification(
        id = id,
        packageName = "example.app",
        appLabel = appLabel,
        title = title,
        text = text,
        postedAt = 1L,
    )

    private class FakeSpeechOutput : SpeechOutput {
        data class Request(val text: String, val onComplete: (SpeechResult) -> Unit)

        val requests = mutableListOf<Request>()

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

        fun texts(): List<String> = requests.map(Request::text)

        fun completeLast(result: SpeechResult) {
            requests.last().onComplete(result)
        }
    }
}
