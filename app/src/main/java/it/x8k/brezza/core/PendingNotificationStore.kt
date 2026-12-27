package it.x8k.brezza.core

data class IncomingNotification(
    val id: String,
    val packageName: String,
    val title: String,
    val text: String,
    val postedAt: Long,
) {
    fun sanitized(maxTextLength: Int = 4_000): IncomingNotification? {
        val cleanPackage = packageName.trim()
        val cleanTitle = title.trim().take(500)
        val cleanText = text.trim().take(maxTextLength)
        if (cleanPackage.isEmpty() || (cleanTitle.isEmpty() && cleanText.isEmpty())) {
            return null
        }
        return copy(
            packageName = cleanPackage,
            title = cleanTitle,
            text = cleanText,
        )
    }
}

data class StoredNotification(
    val notification: IncomingNotification,
    val read: Boolean = false,
)

interface PendingNotificationStore {
    fun save(notification: IncomingNotification)
    fun latest(): StoredNotification?
    fun markRead(id: String)
    fun hasUnread(): Boolean
}

class InMemoryPendingNotificationStore : PendingNotificationStore {
    private val lock = Any()
    private var latest: StoredNotification? = null

    override fun save(notification: IncomingNotification) {
        synchronized(lock) {
            latest = StoredNotification(notification)
        }
    }

    override fun latest(): StoredNotification? = synchronized(lock) {
        latest
    }

    override fun markRead(id: String) {
        synchronized(lock) {
            latest = latest?.takeIf { it.notification.id == id }?.copy(read = true)
        }
    }

    override fun hasUnread(): Boolean = synchronized(lock) {
        latest?.read == false
    }
}
