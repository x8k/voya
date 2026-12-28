package it.x8k.brezza.notifications

import android.app.Notification
import android.service.notification.StatusBarNotification
import it.x8k.brezza.core.IncomingNotification

object StatusBarNotificationMapper {
    fun map(statusBarNotification: StatusBarNotification): IncomingNotification? {
        val notification = statusBarNotification.notification
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) {
            return null
        }
        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        return IncomingNotification(
            id = "${statusBarNotification.packageName}:${statusBarNotification.id}:${statusBarNotification.postTime}",
            packageName = statusBarNotification.packageName,
            title = title,
            text = text,
            postedAt = statusBarNotification.postTime,
        ).sanitized()
    }
}
