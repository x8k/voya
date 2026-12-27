package it.x8k.brezza.platform

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import it.x8k.brezza.CallConfirmationActivity
import it.x8k.brezza.R
import it.x8k.brezza.core.CallChannel
import it.x8k.brezza.core.CallRequest
import it.x8k.brezza.core.CallRequestNotifier

class CallConfirmationNotifier(
    private val context: Context,
) : CallRequestNotifier {
    override fun notify(request: CallRequest) {
        BrezzaNotifications.ensureChannels(context)
        val intent = Intent(context, CallConfirmationActivity::class.java)
            .putExtra(CallConfirmationActivity.EXTRA_CHANNEL, request.channel.name)
            .putExtra(CallConfirmationActivity.EXTRA_NUMBER, request.number)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pendingIntent = PendingIntent.getActivity(
            context,
            1,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val message = if (request.channel == CallChannel.PHONE) {
            "Tocca per aprire il dialer e confermare"
        } else {
            "Tocca per aprire la chat Signal e avviare la chiamata"
        }
        val notification = Notification.Builder(context, BrezzaNotifications.CALL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_brezza)
            .setContentTitle("Conferma richiesta Brezza")
            .setContentText(message)
            .setCategory(Notification.CATEGORY_CALL)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        context.getSystemService(android.app.NotificationManager::class.java)
            .notify(CALL_NOTIFICATION_ID, notification)
    }

    private companion object {
        const val CALL_NOTIFICATION_ID = 1002
    }
}
