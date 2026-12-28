package it.x8k.voya.core

class ReadLatestNotificationUseCase(
    private val store: PendingNotificationStore,
) {
    fun execute(): IncomingNotification? {
        val latest = store.latest()?.takeIf { !it.read } ?: return null
        store.markRead(latest.notification.id)
        return latest.notification
    }
}

class NotificationSpeechFormatter {
    fun format(notification: IncomingNotification): String {
        val source = notification.title.ifBlank { notification.packageName }
        val body = notification.text.ifBlank { notification.title }
        return if (body == source) {
            "Notifica da $source."
        } else {
            "Notifica da $source. $body"
        }
    }
}
