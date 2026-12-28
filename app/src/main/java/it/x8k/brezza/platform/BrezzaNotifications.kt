package it.x8k.brezza.platform

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import it.x8k.brezza.R

object BrezzaNotifications {
    const val COMBADGE_CHANNEL_ID = "combadge"
    const val CALL_CHANNEL_ID = "calls"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                COMBADGE_CHANNEL_ID,
                context.getString(R.string.combadge_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CALL_CHANNEL_ID,
                context.getString(R.string.calls_channel),
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
    }
}
