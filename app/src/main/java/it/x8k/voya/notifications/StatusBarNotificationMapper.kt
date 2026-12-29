package it.x8k.voya.notifications

import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.service.notification.StatusBarNotification
import it.x8k.voya.core.IncomingNotification

data class NotificationIdentity(
    val id: String,
    val packageName: String,
)

object StatusBarNotificationMapper {
    fun identity(statusBarNotification: StatusBarNotification): NotificationIdentity = identity(
        packageName = statusBarNotification.packageName,
        id = statusBarNotification.id,
        key = statusBarNotification.key,
    )

    internal fun identity(packageName: String, id: Int, key: String?): NotificationIdentity =
        NotificationIdentity(
            id = if (key.isNullOrBlank()) "$packageName:$id" else key,
            packageName = packageName,
        )

    fun map(
        statusBarNotification: StatusBarNotification,
        appLabel: String = statusBarNotification.packageName,
    ): IncomingNotification? {
        val notification = statusBarNotification.notification
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) {
            return null
        }
        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?.takeIf(String::isNotBlank)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val identity = identity(statusBarNotification)
        return IncomingNotification(
            id = identity.id,
            packageName = identity.packageName,
            appLabel = appLabel,
            title = title,
            text = text,
            postedAt = statusBarNotification.postTime,
        ).sanitized()
    }

    fun appLabel(context: Context, packageName: String): String = try {
        val packageManager = context.packageManager
        val applicationInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getApplicationInfo(
                packageName,
                PackageManager.ApplicationInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getApplicationInfo(packageName, 0)
        }
        packageManager.getApplicationLabel(applicationInfo).toString()
    } catch (_: Exception) {
        packageName
    }
}
