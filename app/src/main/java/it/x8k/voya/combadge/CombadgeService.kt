package it.x8k.voya.combadge

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import it.x8k.voya.MainActivity
import it.x8k.voya.R
import it.x8k.voya.VoyaApplication
import it.x8k.voya.core.CombadgeController
import it.x8k.voya.core.IncomingNotification
import it.x8k.voya.platform.AndroidSpeechInput
import it.x8k.voya.platform.VoyaNotifications
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class CombadgeService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var speechInput: AndroidSpeechInput
    private lateinit var controller: CombadgeController
    private lateinit var ioExecutor: ExecutorService
    private var foreground = false
    private val applicationContainer by lazy {
        (application as VoyaApplication).container
    }
    private val openInteractionWindow = Runnable {
        applicationContainer.notificationWindow.open()
    }
    private var sessionTimeout: Runnable? = null
    private val notificationListener: (IncomingNotification) -> Unit = {
        mainHandler.post {
            applicationContainer.alertPlayer.playNotificationAlert()
            mainHandler.removeCallbacks(openInteractionWindow)
            mainHandler.postDelayed(openInteractionWindow, ALERT_TO_WINDOW_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        VoyaNotifications.ensureChannels(this)
        speechInput = AndroidSpeechInput(this)
        ioExecutor = Executors.newSingleThreadExecutor()
        val mainExecutor = Executor { command -> mainHandler.post(command) }
        controller = CombadgeController(
            speechInput = speechInput,
            gatewayProvider = applicationContainer.gatewayProvider,
            directiveHandlerFactory = applicationContainer.directiveHandlerFactory,
            speechOutput = applicationContainer.speechOutput,
            store = applicationContainer.store,
            notificationWindow = applicationContainer.notificationWindow,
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
            ACTION_INTERRUPT -> {
                controller.interrupt()
                cancelSessionTimeout()
                applicationContainer.bluetoothAudioRouter.release(AUDIO_OWNER)
                return START_NOT_STICKY
            }
            ACTION_LISTEN -> {
                if (foreground) {
                    applicationContainer.bluetoothAudioRouter.acquire(AUDIO_OWNER)
                    val token = controller.onCombadgePressed() ?: controller.currentSessionToken()
                    if (token != null) {
                        scheduleSessionTimeout(token)
                    }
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
        mainHandler.removeCallbacks(openInteractionWindow)
        cancelSessionTimeout()
        applicationContainer.dispatcher.removeListener(notificationListener)
        applicationContainer.notificationWindow.clear()
        applicationContainer.bluetoothAudioRouter.release(AUDIO_OWNER)
        controller.stop()
        speechInput.close()
        ioExecutor.shutdownNow()
        foreground = false
        isRunning = false
        super.onDestroy()
    }

    private fun cancelSessionTimeout() {
        sessionTimeout?.let(mainHandler::removeCallbacks)
        sessionTimeout = null
    }

    private fun scheduleSessionTimeout(token: CombadgeController.SessionToken) {
        cancelSessionTimeout()
        val timeout = Runnable {
            if (controller.stopSession(token)) {
                applicationContainer.bluetoothAudioRouter.release(AUDIO_OWNER)
            }
        }
        sessionTimeout = timeout
        mainHandler.postDelayed(timeout, SESSION_TIMEOUT_MS)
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
        val interrupt = PendingIntent.getService(
            this,
            2,
            Intent(this, CombadgeService::class.java).setAction(ACTION_INTERRUPT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this,
            3,
            Intent(this, CombadgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, VoyaNotifications.COMBADGE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_voya_notification)
            .setContentTitle(getString(R.string.combadge_notification_title))
            .setContentText(getString(R.string.combadge_notification_text))
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(openApp)
            .addAction(
                Notification.Action.Builder(null, getString(R.string.speak_action), listen).build(),
            )
            .addAction(
                Notification.Action.Builder(null, getString(R.string.stop_speaking), interrupt).build(),
            )
            .addAction(
                Notification.Action.Builder(null, getString(R.string.stop_action), stop).build(),
            )
            .build()
    }

    companion object {
        const val ACTION_LISTEN = "it.x8k.voya.action.LISTEN"
        const val ACTION_INTERRUPT = "it.x8k.voya.action.INTERRUPT"
        const val ACTION_STOP = "it.x8k.voya.action.STOP"
        private const val NOTIFICATION_ID = 1001
        private const val ALERT_TO_WINDOW_MS = 500L
        private const val SESSION_TIMEOUT_MS = 60_000L
        private const val AUDIO_OWNER = "combadge-service"

        @Volatile
        var isRunning: Boolean = false
            private set
    }
}
