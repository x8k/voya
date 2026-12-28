package it.x8k.brezza.combadge

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import it.x8k.brezza.BrezzaApplication
import it.x8k.brezza.MainActivity
import it.x8k.brezza.R
import it.x8k.brezza.core.CombadgeController
import it.x8k.brezza.core.IncomingNotification
import it.x8k.brezza.platform.AndroidSpeechInput
import it.x8k.brezza.platform.BrezzaNotifications
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class CombadgeService : Service() {
    private lateinit var speechInput: AndroidSpeechInput
    private lateinit var controller: CombadgeController
    private lateinit var ioExecutor: ExecutorService
    private var foreground = false
    private val applicationContainer by lazy {
        (application as BrezzaApplication).container
    }
    private val notificationListener: (IncomingNotification) -> Unit = {
        applicationContainer.alertPlayer.playNotificationAlert()
    }

    override fun onCreate() {
        super.onCreate()
        BrezzaNotifications.ensureChannels(this)
        speechInput = AndroidSpeechInput(this)
        ioExecutor = Executors.newSingleThreadExecutor()
        val mainExecutor = Executor { command ->
            Handler(Looper.getMainLooper()).post(command)
        }
        controller = CombadgeController(
            speechInput = speechInput,
            gatewayProvider = applicationContainer.gatewayProvider,
            directiveHandler = applicationContainer.directiveHandler,
            speechOutput = applicationContainer.speechOutput,
            store = applicationContainer.store,
            ioExecutor = ioExecutor,
            callbackExecutor = mainExecutor,
        )
        applicationContainer.dispatcher.addListener(notificationListener)
        isRunning = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_LISTEN -> {
                if (foreground) {
                    controller.onCombadgePressed()
                } else {
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            else -> if (!foreground) {
                try {
                    startForeground(NOTIFICATION_ID, persistentNotification())
                    foreground = true
                } catch (_: SecurityException) {
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        applicationContainer.dispatcher.removeListener(notificationListener)
        controller.stop()
        speechInput.close()
        ioExecutor.shutdownNow()
        foreground = false
        isRunning = false
        super.onDestroy()
    }

    private fun persistentNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val listen = PendingIntent.getService(
            this,
            1,
            Intent(this, CombadgeService::class.java).setAction(ACTION_LISTEN),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this,
            2,
            Intent(this, CombadgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, BrezzaNotifications.COMBADGE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_brezza)
            .setContentTitle(getString(R.string.combadge_notification_title))
            .setContentText(getString(R.string.combadge_notification_text))
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(openApp)
            .addAction(
                Notification.Action.Builder(null, getString(R.string.speak_action), listen).build(),
            )
            .addAction(
                Notification.Action.Builder(null, getString(R.string.stop_action), stop).build(),
            )
            .build()
    }

    companion object {
        const val ACTION_LISTEN = "it.x8k.brezza.action.LISTEN"
        const val ACTION_STOP = "it.x8k.brezza.action.STOP"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set
    }
}
