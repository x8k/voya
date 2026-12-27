package it.x8k.brezza.platform

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

object BrezzaNotifications {
    const val COMBADGE_CHANNEL_ID = "combadge"
    const val CALL_CHANNEL_ID = "calls"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                COMBADGE_CHANNEL_ID,
                "Combadge",
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CALL_CHANNEL_ID,
                "Conferme chiamata",
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
    }
}
