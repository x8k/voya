package it.x8k.voya.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationSpeechFormatterTest {
    private val formatter = NotificationSpeechFormatter()

    @Test
    fun summariesUseAtMostThreeNewestAppLabelsAndTitles() {
        val notifications = (1L..4L).map { version ->
            StoredNotification(
                notification = IncomingNotification(
                    id = "id$version",
                    packageName = "pkg$version",
                    appLabel = "App$version",
                    title = "Title$version",
                    text = "Private$version",
                    postedAt = version,
                ),
                version = version,
            )
        }.reversed()

        val summaries = formatter.summaries(notifications).utterances

        assertEquals(
            listOf("App4. Title4", "App3. Title3", "App2. Title2"),
            summaries,
        )
        assertTrue(summaries.none { it.contains("Private") })
    }

    @Test
    fun fullContentIsChunkedWithoutSanitizerTruncationOrTextLoss() {
        val text = (1..80).joinToString(" ") { "parola$it" } + " FINE"
        val notification = IncomingNotification(
            id = "id",
            packageName = "pkg",
            appLabel = "App",
            title = "Title",
            text = text,
            postedAt = 1L,
        )

        val chunks = formatter.content(notification).utterances

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= SpeechTextSanitizer.MAX_SPOKEN_CHARS })
        assertTrue(chunks.all { SpeechTextSanitizer.sanitize(it) == it })
        assertEquals(
            SpeechTextSanitizer.sanitizeFull("App. Title. $text"),
            chunks.joinToString(" "),
        )
        assertTrue(chunks.last().endsWith("FINE"))
    }

    @Test
    fun longUnbrokenContentIsNotDropped() {
        val text = "x".repeat(5_000)
        val notification = IncomingNotification(
            id = "id",
            packageName = "pkg",
            appLabel = "",
            title = "",
            text = text,
            postedAt = 1L,
        )

        val chunks = formatter.content(notification).utterances

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= SpeechTextSanitizer.MAX_SPOKEN_CHARS })
        assertTrue(chunks.all { SpeechTextSanitizer.sanitize(it) == it })
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun fixedPointSanitizationKeepsBoundaryChunkStable() {
        val appLabel = "A".repeat(262)
        val notification = IncomingNotification(
            id = "id",
            packageName = "pkg",
            appLabel = appLabel,
            title = "",
            text = "www .example.com",
            postedAt = 1L,
        )

        val chunks = formatter.content(notification).utterances

        assertEquals(listOf("$appLabel."), chunks)
        assertTrue(chunks.all { SpeechTextSanitizer.sanitize(it) == it })
    }

    @Test(timeout = 10_000)
    fun unmatchedLongContentChunksInLinearTime() {
        val raw = "A" + "[".repeat(1_000_000)
        val notification = IncomingNotification(
            id = "id",
            packageName = "pkg",
            appLabel = "",
            title = "",
            text = raw,
            postedAt = 1L,
        )

        val result = formatter.content(notification)

        assertTrue(result.contentComplete)
        assertEquals((raw.length + 278) / 279, result.utterances.size)
        assertEquals(raw, result.utterances.joinToString(""))
    }

    @Test
    fun incompleteSanitizationProducesNoSpeakableChunks() {
        val notification = IncomingNotification(
            id = "id",
            packageName = "pkg",
            appLabel = "App",
            title = "Title",
            text = "[[x](u)](u) Hello, +39 333." + " A".repeat(50_000),
            postedAt = 1L,
        )

        val result = formatter.content(notification)

        assertFalse(result.contentComplete)
        assertTrue(result.utterances.isEmpty())
    }

    @Test
    fun supplementaryCodePointsAreNeverSplitAcrossChunks() {
        val text = String(Character.toChars(0x10400)).repeat(140)
        val notification = IncomingNotification(
            id = "id",
            packageName = "pkg",
            appLabel = "",
            title = "",
            text = text,
            postedAt = 1L,
        )

        val result = formatter.content(notification)

        assertTrue(result.contentComplete)
        assertEquals(listOf(278, 2), result.utterances.map(String::length))
        assertEquals(text, result.utterances.joinToString(""))
    }

    @Test
    fun unpairedSurrogatesProduceNoSpeakableChunks() {
        listOf("\uD801", "\uDC00", "A\uD801B").forEach { text ->
            val notification = IncomingNotification(
                id = "id",
                packageName = "pkg",
                appLabel = "",
                title = "",
                text = text,
                postedAt = 1L,
            )

            val result = formatter.content(notification)

            assertFalse(result.contentComplete)
            assertTrue(result.utterances.isEmpty())
        }
    }

    @Test
    fun markupCannotFormAcrossFieldBoundaries() {
        val notification = IncomingNotification(
            id = "id",
            packageName = "example.app",
            appLabel = "A",
            title = "<",
            text = "B>",
            postedAt = 1L,
        )

        val result = formatter.content(notification)

        assertTrue(result.contentComplete)
        assertEquals("A. <. B>", result.utterances.joinToString(" "))
    }

    @Test
    fun unicodeNumericCategoriesAreSpeakable() {
        listOf("²", "Ⅳ").forEach { value ->
            val notification = IncomingNotification(
                id = "id",
                packageName = "example.app",
                appLabel = value,
                title = "",
                text = value,
                postedAt = 1L,
            )

            val result = formatter.content(notification)

            assertTrue(result.contentComplete)
            assertEquals(listOf(value), result.utterances)
        }
    }

    @Test
    fun malformedMarkupIsRejectedBeforeSanitization() {
        val notification = IncomingNotification(
            id = "id",
            packageName = "example.app",
            appLabel = "A",
            title = "",
            text = "<\uD801>",
            postedAt = 1L,
        )

        val result = formatter.content(notification)

        assertFalse(result.contentComplete)
        assertTrue(result.utterances.isEmpty())
    }

    @Test
    fun separatorOnlyContentIsIncomplete() {
        val notification = IncomingNotification(
            id = "id",
            packageName = "example.app",
            appLabel = "**",
            title = "✅",
            text = ":)",
            postedAt = 1L,
        )

        val result = formatter.content(notification)

        assertFalse(result.contentComplete)
        assertTrue(result.utterances.isEmpty())
    }

    @Test
    fun emptyAfterDistinctAndCleanupIsIncomplete() {
        val notification = IncomingNotification(
            id = "id",
            packageName = "example.app",
            appLabel = "✅",
            title = "",
            text = "✅",
            postedAt = 1L,
        )

        val result = formatter.content(notification)

        assertFalse(result.contentComplete)
        assertTrue(result.utterances.isEmpty())
    }

    @Test
    fun emptySpeakableContentIsIncomplete() {
        val notification = IncomingNotification(
            id = "id",
            packageName = "pkg",
            appLabel = "",
            title = "",
            text = "✅",
            postedAt = 1L,
        )

        val result = formatter.content(notification)

        assertFalse(result.contentComplete)
        assertTrue(result.utterances.isEmpty())
    }
}
