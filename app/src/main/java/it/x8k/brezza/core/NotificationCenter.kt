package it.x8k.brezza.core

interface NotificationEventDispatcher {
    fun addListener(listener: (IncomingNotification) -> Unit)
    fun removeListener(listener: (IncomingNotification) -> Unit)
    fun dispatch(notification: IncomingNotification)
}

class InMemoryNotificationEventDispatcher : NotificationEventDispatcher {
    private val lock = Any()
    private val listeners = mutableListOf<(IncomingNotification) -> Unit>()

    override fun addListener(listener: (IncomingNotification) -> Unit) {
        synchronized(lock) {
            listeners.add(listener)
        }
    }

    override fun removeListener(listener: (IncomingNotification) -> Unit) {
        synchronized(lock) {
            listeners.remove(listener)
        }
    }

    override fun dispatch(notification: IncomingNotification) {
        val snapshot = synchronized(lock) {
            listeners.toList()
        }
        snapshot.forEach { it(notification) }
    }
}

class NotificationCenter(
    private val store: PendingNotificationStore,
    private val dispatcher: NotificationEventDispatcher,
    private val ownPackageName: String,
) {
    fun accept(notification: IncomingNotification): Boolean {
        val sanitized = notification.sanitized() ?: return false
        if (sanitized.packageName == ownPackageName) {
            return false
        }
        store.save(sanitized)
        dispatcher.dispatch(sanitized)
        return true
    }
}
