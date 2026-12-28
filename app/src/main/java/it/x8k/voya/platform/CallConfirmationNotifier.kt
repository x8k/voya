package it.x8k.voya.platform

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import it.x8k.voya.CallConfirmationActivity
import it.x8k.voya.R
import it.x8k.voya.core.CallChannel
import it.x8k.voya.core.CallConfirmationRegistry
import it.x8k.voya.core.CallRequest
import it.x8k.voya.core.CallRequestNotifier

class CallConfirmationNotifier(
    private val context: Context,
    private val registry: CallConfirmationRegistry,
) : CallRequestNotifier {
    override fun notify(request: CallRequest) {
        registry.transaction {
            VoyaNotifications.ensureChannels(context)
            val token = registry.issue(request)
            val intent = Intent(context, CallConfirmationActivity::class.java)
                .putExtra(CallConfirmationActivity.EXTRA_CHANNEL, request.channel.name)
                .putExtra(CallConfirmationActivity.EXTRA_NUMBER, request.number)
                .putExtra(CallConfirmationActivity.EXTRA_REQUEST_ID, token.id)
                .putExtra(CallConfirmationActivity.EXTRA_REQUESTED_AT, token.requestedAt)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val pendingIntent = PendingIntent.getActivity(
                context,
                CALL_NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT,
            )
            val message = if (request.channel == CallChannel.PHONE) {
                context.getString(R.string.confirm_phone_message)
            } else {
                context.getString(R.string.confirm_signal_message)
            }
            val notification = Notification.Builder(context, VoyaNotifications.CALL_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_voya_notification)
                .setContentTitle(context.getString(R.string.call_confirmation_title))
                .setContentText(message)
                .setCategory(Notification.CATEGORY_CALL)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setTimeoutAfter(CallConfirmationRegistry.DEFAULT_TIMEOUT_MS)
                .setContentIntent(pendingIntent)
                .build()
            context.getSystemService(android.app.NotificationManager::class.java)
                .notify(CALL_NOTIFICATION_ID, notification)
        }
    }

    private companion object {
        const val CALL_NOTIFICATION_ID = 1002
    }
}
