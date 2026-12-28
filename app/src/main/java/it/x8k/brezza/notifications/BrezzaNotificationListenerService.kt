package it.x8k.brezza.notifications

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import it.x8k.brezza.BrezzaApplication

class BrezzaNotificationListenerService : NotificationListenerService() {
    override fun onNotificationPosted(statusBarNotification: StatusBarNotification) {
        val notification = StatusBarNotificationMapper.map(statusBarNotification) ?: return
        (application as BrezzaApplication).container.notificationCenter.accept(notification)
    }
}
