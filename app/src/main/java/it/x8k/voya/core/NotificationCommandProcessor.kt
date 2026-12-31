package it.x8k.voya.core

data class NotificationSpeechPlan(
    val utterances: List<String>,
    val match: NotificationLookup.Unique? = null,
    val requireFreshPtt: Boolean = false,
)

sealed interface NotificationPreparation {
    data class Ready(val plan: NotificationSpeechPlan) : NotificationPreparation
    data class Active(val notifications: List<StoredNotification>) : NotificationPreparation
    data class Content(val match: NotificationLookup.Unique) : NotificationPreparation
}

interface NotificationCommandProcessor {
    fun prepareActiveNotifications(): NotificationPreparation
    fun prepareReadNotification(query: String): NotificationPreparation
    fun format(
        preparation: NotificationPreparation,
        fence: () -> Boolean = { true },
    ): NotificationSpeechPlan
    fun revalidate(preparation: NotificationPreparation): Boolean
    fun invalidNotification(): NotificationSpeechPlan
    fun executeFenced(
        plan: NotificationSpeechPlan,
        markRead: (NotificationLookup.Unique) -> Boolean,
        fence: () -> Boolean,
        onComplete: (SpeechResult) -> Unit,
    )

    fun execute(
        plan: NotificationSpeechPlan,
        markRead: (NotificationLookup.Unique) -> Boolean,
        onComplete: (SpeechResult) -> Unit = {},
    ) = executeFenced(plan, markRead, { true }, onComplete)

    /** The fence must be nonblocking and atomic with the implementation's generation change. */
    fun cancelPending(fence: () -> Boolean)

    fun cancelPending() = cancelPending { true }
}

class LocalNotificationCommandProcessor(
    private val store: PendingNotificationStore,
    output: SpeechOutput,
    private val formatter: NotificationSpeechFormatter = NotificationSpeechFormatter(),
    private val onRead: (StoredNotification) -> Unit = {},
) : NotificationCommandProcessor {
    private val sequencer = SpeechSequencer(output)

    override fun prepareActiveNotifications(): NotificationPreparation {
        val active = store.active()
        return if (active.isEmpty()) {
            NotificationPreparation.Ready(NotificationSpeechPlan(listOf(EMPTY_MESSAGE)))
        } else {
            NotificationPreparation.Active(active)
        }
    }

    override fun prepareReadNotification(query: String): NotificationPreparation =
        when (val match = store.match(query)) {
            is NotificationLookup.Unique -> NotificationPreparation.Content(match)
            NotificationLookup.NotFound,
            NotificationLookup.Ambiguous -> NotificationPreparation.Ready(terminalPlan())
        }

    fun activeNotifications(): NotificationSpeechPlan =
        format(prepareActiveNotifications(), { true })

    fun readNotification(query: String): NotificationSpeechPlan =
        format(prepareReadNotification(query), { true })

    override fun format(
        preparation: NotificationPreparation,
        fence: () -> Boolean,
    ): NotificationSpeechPlan {
        checkSpeechProcessingFence(fence)
        return when (preparation) {
            is NotificationPreparation.Ready -> preparation.plan
            is NotificationPreparation.Active -> formatActive(preparation.notifications, fence)
            is NotificationPreparation.Content -> formatContent(preparation.match, fence)
        }
    }

    override fun revalidate(preparation: NotificationPreparation): Boolean =
        when (preparation) {
            is NotificationPreparation.Ready -> true
            is NotificationPreparation.Active -> {
                val current = store.active()
                preparation.notifications.all { expected ->
                    current.any { candidate ->
                        candidate.notification.id == expected.notification.id &&
                            candidate.version == expected.version
                    }
                }
            }
            is NotificationPreparation.Content -> {
                val expected = preparation.match
                when (val current = store.match(expected.query)) {
                    is NotificationLookup.Unique ->
                        current.stored.notification.id == expected.stored.notification.id &&
                            current.stored.version == expected.stored.version
                    NotificationLookup.NotFound,
                    NotificationLookup.Ambiguous -> false
                }
            }
        }

    override fun invalidNotification(): NotificationSpeechPlan = terminalPlan()

    override fun executeFenced(
        plan: NotificationSpeechPlan,
        markRead: (NotificationLookup.Unique) -> Boolean,
        fence: () -> Boolean,
        onComplete: (SpeechResult) -> Unit,
    ) {
        sequencer.speakAllFenced(plan.utterances, fence) { result ->
            val match = plan.match
            if (result == SpeechResult.DONE && match != null && markRead(match)) {
                store.active()
                    .firstOrNull {
                        it.notification.id == match.stored.notification.id &&
                            it.version == match.stored.version
                    }
                    ?.let(onRead)
            }
            onComplete(result)
        }
    }

    override fun cancelPending(fence: () -> Boolean) = sequencer.cancelPending(fence)

    private fun formatActive(
        notifications: List<StoredNotification>,
        fence: () -> Boolean,
    ): NotificationSpeechPlan {
        val formatted = formatter.summaries(notifications, fence)
        return if (formatted.contentComplete && formatted.utterances.isNotEmpty()) {
            NotificationSpeechPlan(formatted.utterances)
        } else {
            unreadableTerminalPlan()
        }
    }

    private fun formatContent(
        match: NotificationLookup.Unique,
        fence: () -> Boolean,
    ): NotificationSpeechPlan {
        val formatted = formatter.content(match.stored.notification, fence)
        return when {
            !formatted.contentComplete || formatted.utterances.isEmpty() -> unreadableTerminalPlan()
            else -> NotificationSpeechPlan(
                utterances = formatted.utterances,
                match = match,
            )
        }
    }

    private fun terminalPlan() = NotificationSpeechPlan(
        utterances = listOf(TERMINAL_MESSAGE),
        requireFreshPtt = true,
    )

    private fun unreadableTerminalPlan() = NotificationSpeechPlan(
        utterances = listOf(UNREADABLE_TERMINAL_MESSAGE),
        requireFreshPtt = true,
    )

    companion object {
        const val EMPTY_MESSAGE = "Non ci sono notifiche attive."
        const val UNREADABLE_TERMINAL_MESSAGE =
            "Il contenuto della notifica non è leggibile. Premi il pulsante e riprova."
        const val TERMINAL_MESSAGE =
            "Non posso identificare una sola notifica. Premi il pulsante e specifica app o titolo."
    }
}
