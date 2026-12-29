package it.x8k.voya.core

data class IncomingNotification(
    val id: String,
    val packageName: String,
    val title: String,
    val text: String,
    val postedAt: Long,
    val appLabel: String = "",
) {
    fun sanitized(maxTextLength: Int = Int.MAX_VALUE): IncomingNotification? {
        val cleanId = id.trim()
        val cleanPackage = packageName.trim()
        val cleanTitle = title.trim()
        val cleanText = text.trim().take(maxTextLength)
        val cleanAppLabel = appLabel.trim().ifEmpty { cleanPackage }
        if (cleanId.isEmpty() || cleanPackage.isEmpty() ||
            (cleanTitle.isEmpty() && cleanText.isEmpty())
        ) {
            return null
        }
        return copy(
            id = cleanId,
            packageName = cleanPackage,
            title = cleanTitle,
            text = cleanText,
            appLabel = cleanAppLabel,
        )
    }

    internal fun hasSameContent(other: IncomingNotification): Boolean =
        packageName == other.packageName &&
            appLabel == other.appLabel &&
            title == other.title &&
            text == other.text
}

data class StoredNotification(
    val notification: IncomingNotification,
    val read: Boolean = false,
    val version: Long = 0L,
)

enum class NotificationSaveResult {
    CREATED,
    UPDATED,
    UNCHANGED,
}

sealed interface NotificationLookup {
    class Unique internal constructor(
        val stored: StoredNotification,
        internal val query: String,
    ) : NotificationLookup

    data object NotFound : NotificationLookup
    data object Ambiguous : NotificationLookup
}

interface PendingNotificationStore {
    fun save(notification: IncomingNotification): NotificationSaveResult
    fun remove(id: String): Boolean
    fun reconcile(notifications: List<IncomingNotification>): Boolean
    fun active(): List<StoredNotification>
    fun match(query: String): NotificationLookup
    fun markRead(match: NotificationLookup.Unique): Boolean

    fun latest(): StoredNotification? = active().firstOrNull()

    fun hasUnread(): Boolean = active().any { !it.read }
}

class InMemoryPendingNotificationStore(
    private val capacity: Int = 20,
) : PendingNotificationStore {
    private val lock = Any()
    private val slots = LinkedHashMap<String, StoredNotification>()
    private var sequence = 0L

    init {
        require(capacity > 0)
    }

    override fun save(notification: IncomingNotification): NotificationSaveResult {
        val sanitized = notification.sanitized() ?: return NotificationSaveResult.UNCHANGED
        return synchronized(lock) {
            saveLocked(sanitized)
        }
    }

    override fun remove(id: String): Boolean = synchronized(lock) {
        slots.remove(id.trim()) != null
    }

    override fun reconcile(notifications: List<IncomingNotification>): Boolean = synchronized(lock) {
        val activeById = LinkedHashMap<String, IncomingNotification>()
        notifications.forEach { notification ->
            val sanitized = notification.sanitized()
            if (sanitized != null) {
                activeById[sanitized.id] = sanitized
            }
        }
        var changed = false
        val retainedIds = activeById.keys
        val removed = slots.keys.filter { it !in retainedIds }
        removed.forEach { id ->
            slots.remove(id)
            changed = true
        }
        activeById.values
            .sortedBy(IncomingNotification::postedAt)
            .forEach { notification ->
                if (saveLocked(notification) != NotificationSaveResult.UNCHANGED) {
                    changed = true
                }
            }
        changed
    }

    override fun active(): List<StoredNotification> = synchronized(lock) {
        slots.values.sortedByDescending(StoredNotification::version)
    }

    override fun match(query: String): NotificationLookup = synchronized(lock) {
        val matches = matchingLocked(query)
        when (matches.size) {
            0 -> NotificationLookup.NotFound
            1 -> NotificationLookup.Unique(matches.single(), query.trim())
            else -> NotificationLookup.Ambiguous
        }
    }

    override fun markRead(match: NotificationLookup.Unique): Boolean = synchronized(lock) {
        val id = match.stored.notification.id
        val current = slots[id] ?: return@synchronized false
        if (current.version != match.stored.version || current.read) {
            return@synchronized false
        }
        val matches = matchingLocked(match.query)
        if (matches.size != 1 || matches.single().notification.id != id) {
            return@synchronized false
        }
        slots[id] = current.copy(read = true)
        true
    }

    private fun saveLocked(notification: IncomingNotification): NotificationSaveResult {
        val existing = slots[notification.id]
        if (existing?.notification == notification) {
            return NotificationSaveResult.UNCHANGED
        }
        val result = if (existing == null) {
            NotificationSaveResult.CREATED
        } else {
            NotificationSaveResult.UPDATED
        }
        val read = existing?.read == true && existing.notification.hasSameContent(notification)
        slots[notification.id] = StoredNotification(
            notification = notification,
            read = read,
            version = ++sequence,
        )
        while (slots.size > capacity) {
            val oldestId = slots.values.minByOrNull(StoredNotification::version)
                ?.notification?.id
                ?: break
            slots.remove(oldestId)
        }
        return result
    }

    private fun matchingLocked(query: String): List<StoredNotification> {
        val normalizedQuery = TextNormalizer.normalize(query)
        if (normalizedQuery.isEmpty()) {
            return emptyList()
        }
        val compactQuery = normalizedQuery.replace(" ", "")
        return slots.values.filter { stored ->
            val notification = stored.notification
            listOf(notification.appLabel, notification.title, notification.packageName).any { field ->
                val compactField = TextNormalizer.normalize(field).replace(" ", "")
                compactField.isNotEmpty() && compactField.contains(compactQuery)
            }
        }.sortedByDescending(StoredNotification::version)
    }
}
