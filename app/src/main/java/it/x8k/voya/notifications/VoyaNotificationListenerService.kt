package it.x8k.voya.notifications

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import it.x8k.voya.VoyaApplication
import it.x8k.voya.core.NotificationCenter

class VoyaNotificationListenerService : NotificationListenerService() {
    override fun onNotificationPosted(statusBarNotification: StatusBarNotification) {
        val center = notificationCenter()
        val identity = StatusBarNotificationMapper.identity(statusBarNotification)
        val notification = StatusBarNotificationMapper.map(
            statusBarNotification,
            StatusBarNotificationMapper.appLabel(this, identity.packageName),
        )
        if (notification == null) {
            center.remove(identity.id, identity.packageName)
        } else {
            center.accept(notification)
        }
    }

    override fun onNotificationRemoved(statusBarNotification: StatusBarNotification) {
        val identity = StatusBarNotificationMapper.identity(statusBarNotification)
        notificationCenter().remove(identity.id, identity.packageName)
    }

    override fun onListenerConnected() {
        val active = activeNotifications.orEmpty().mapNotNull { statusBarNotification ->
            StatusBarNotificationMapper.map(
                statusBarNotification,
                StatusBarNotificationMapper.appLabel(this, statusBarNotification.packageName),
            )
        }
        notificationCenter().reconcile(active)
    }

    private fun notificationCenter(): NotificationCenter =
        (application as VoyaApplication).container.notificationCenter
}
