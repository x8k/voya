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
import it.x8k.voya.core.NotificationEvent
import it.x8k.voya.core.SessionCleanupOwner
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
    private lateinit var notificationExecutor: ExecutorService
    private lateinit var searchExecutor: ExecutorService
    private var foreground = false
    private val applicationContainer by lazy {
        (application as VoyaApplication).container
    }
    private var sessionTimeout: Runnable? = null
    private val sessionCleanupOwner = SessionCleanupOwner()
    private val notificationListener: (NotificationEvent) -> Unit = { event ->
        if (event is NotificationEvent.Added) {
            mainHandler.post {
                applicationContainer.alertPlayer.playNotificationAlert()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        VoyaNotifications.ensureChannels(this)
        speechInput = AndroidSpeechInput(this)
        ioExecutor = Executors.newSingleThreadExecutor()
        notificationExecutor = Executors.newSingleThreadExecutor()
        searchExecutor = Executors.newSingleThreadExecutor()
        val mainExecutor = Executor { command -> mainHandler.post(command) }
        controller = CombadgeController(
            speechInput = speechInput,
            gatewayProvider = applicationContainer.gatewayProvider,
            directiveHandlerFactory = applicationContainer.directiveHandlerFactory,
            notificationProcessorFactory = applicationContainer.notificationProcessorFactory,
            speechOutput = applicationContainer.speechOutput,
            store = applicationContainer.store,
            ioExecutor = ioExecutor,
            notificationExecutor = notificationExecutor,
            callbackExecutor = mainExecutor,
            searchExecutor = searchExecutor,
            terminalSessionListener = { token ->
                mainHandler.post { finishOwnedSession(token) }
            },
        )
        applicationContainer.dispatcher.addListener(notificationListener)
        isRunning = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                sessionCleanupOwner.clear()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_INTERRUPT -> {
                sessionCleanupOwner.clear()
                controller.interrupt()
                cancelSessionTimeout()
                applicationContainer.bluetoothAudioRouter.release(AUDIO_OWNER)
                return START_NOT_STICKY
            }
            ACTION_LISTEN -> {
                if (foreground) {
                    applicationContainer.bluetoothAudioRouter.acquire(AUDIO_OWNER)
                    val token = controller.onCombadgePressed()
                    sessionCleanupOwner.replace(token)
                    if (token != null) {
                        scheduleSessionTimeout(token)
                    } else {
                        applicationContainer.bluetoothAudioRouter.release(AUDIO_OWNER)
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
        sessionCleanupOwner.clear()
        cancelSessionTimeout()
        applicationContainer.dispatcher.removeListener(notificationListener)
        applicationContainer.bluetoothAudioRouter.release(AUDIO_OWNER)
        controller.stop()
        speechInput.close()
        ioExecutor.shutdownNow()
        notificationExecutor.shutdownNow()
        searchExecutor.shutdownNow()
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
            if (!sessionCleanupOwner.owns(token)) {
                return@Runnable
            }
            controller.stopSession(token)
            finishOwnedSession(token)
        }
        sessionTimeout = timeout
        mainHandler.postDelayed(timeout, SESSION_TIMEOUT_MS)
    }

    private fun finishOwnedSession(token: CombadgeController.SessionToken) {
        sessionCleanupOwner.finishIfOwned(token) {
            cancelSessionTimeout()
            applicationContainer.bluetoothAudioRouter.release(AUDIO_OWNER)
        }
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
        private const val SESSION_TIMEOUT_MS = 60_000L
        private const val AUDIO_OWNER = "combadge-service"

        @Volatile
        var isRunning: Boolean = false
            private set
    }
}
