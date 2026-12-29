package it.x8k.voya.core

sealed interface NotificationEvent {
    data class Added(val notification: IncomingNotification) : NotificationEvent
    data class Updated(val notification: IncomingNotification) : NotificationEvent
    data class Removed(val id: String) : NotificationEvent
    data object Reconciled : NotificationEvent
}

interface NotificationEventDispatcher {
    fun addListener(listener: (NotificationEvent) -> Unit)
    fun removeListener(listener: (NotificationEvent) -> Unit)
    fun dispatch(event: NotificationEvent)
}

class InMemoryNotificationEventDispatcher : NotificationEventDispatcher {
    private val lock = Any()
    private val listeners = mutableListOf<(NotificationEvent) -> Unit>()

    override fun addListener(listener: (NotificationEvent) -> Unit) {
        synchronized(lock) {
            listeners.add(listener)
        }
    }

    override fun removeListener(listener: (NotificationEvent) -> Unit) {
        synchronized(lock) {
            listeners.remove(listener)
        }
    }

    override fun dispatch(event: NotificationEvent) {
        val snapshot = synchronized(lock) {
            listeners.toList()
        }
        snapshot.forEach { it(event) }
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
        when (store.save(sanitized)) {
            NotificationSaveResult.CREATED -> dispatcher.dispatch(NotificationEvent.Added(sanitized))
            NotificationSaveResult.UPDATED -> dispatcher.dispatch(NotificationEvent.Updated(sanitized))
            NotificationSaveResult.UNCHANGED -> Unit
        }
        return true
    }

    fun remove(id: String, packageName: String): Boolean {
        val cleanId = id.trim()
        if (cleanId.isEmpty() || packageName.trim() == ownPackageName) {
            return false
        }
        val removed = store.remove(cleanId)
        if (removed) {
            dispatcher.dispatch(NotificationEvent.Removed(cleanId))
        }
        return removed
    }

    fun reconcile(notifications: List<IncomingNotification>): Boolean {
        val active = notifications.mapNotNull { notification ->
            notification.sanitized()?.takeIf { it.packageName != ownPackageName }
        }
        val changed = store.reconcile(active)
        if (changed) {
            dispatcher.dispatch(NotificationEvent.Reconciled)
        }
        return changed
    }
}
