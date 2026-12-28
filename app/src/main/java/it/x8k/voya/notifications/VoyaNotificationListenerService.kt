package it.x8k.voya.notifications

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import it.x8k.voya.VoyaApplication

class VoyaNotificationListenerService : NotificationListenerService() {
    override fun onNotificationPosted(statusBarNotification: StatusBarNotification) {
        val notification = StatusBarNotificationMapper.map(statusBarNotification) ?: return
        (application as VoyaApplication).container.notificationCenter.accept(notification)
    }
}
