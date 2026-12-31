package it.x8k.voya.combadge

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import it.x8k.voya.MainActivity
import it.x8k.voya.R
import it.x8k.voya.VoyaApplication
import it.x8k.voya.core.NotificationEvent
import it.x8k.voya.core.VoiceHostRegistration
import it.x8k.voya.core.VoiceState
import it.x8k.voya.core.VoiceStateListener
import it.x8k.voya.core.VoiceTerminalCause
import it.x8k.voya.platform.VoyaNotifications

class CombadgeService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var foreground = false
    private lateinit var voiceHost: VoiceHostRegistration
    private val applicationContainer by lazy {
        (application as VoyaApplication).container
    }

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
        voiceHost = applicationContainer.voiceSessionCoordinator.register(
            hostId = HOST_ID,
            listener = VoiceStateListener {
                mainHandler.post {
                    if (foreground) {
                        updatePersistentNotification()
                    }
                }
            },
        )
        applicationContainer.dispatcher.addListener(notificationListener)
        isRunning = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                voiceHost.detach()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_INTERRUPT -> {
                // Missing and stale identities fail closed; an old action cannot stop a replacement.
                val requestId = intent?.getLongExtra(
                    EXTRA_ACTIVATION_REQUEST_ID,
                    NO_ACTIVATION_ID,
                ) ?: NO_ACTIVATION_ID
                val activation = voiceHost.currentActivation
                if (requestId != NO_ACTIVATION_ID &&
                    activation != null &&
                    activation.requestId == requestId
                ) {
                    voiceHost.interrupt(activation)
                }
                return START_NOT_STICKY
            }
            ACTION_LISTEN -> {
                if (foreground) {
                    voiceHost.activate()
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
        if (::voiceHost.isInitialized) {
            // A destroyed, non-owning service must not terminate a replacement host's turn.
            voiceHost.detach()
        }
        applicationContainer.dispatcher.removeListener(notificationListener)
        foreground = false
        isRunning = false
        super.onDestroy()
    }

    private fun updatePersistentNotification() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        try {
            manager.notify(NOTIFICATION_ID, persistentNotification())
        } catch (_: SecurityException) {
            // Notification permission can be revoked while the service is running.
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
        val activationRequestId = voiceHost.currentActivation?.requestId ?: NO_ACTIVATION_ID
        val interruptIntent = Intent(this, CombadgeService::class.java)
            .setAction(ACTION_INTERRUPT)
            // PendingIntent equality includes data, unlike extras. Each activation therefore gets
            // a distinct immutable action even when FLAG_UPDATE_CURRENT reuses the request code.
            .setData(Uri.parse("$INTERRUPT_URI_PREFIX$activationRequestId"))
            .putExtra(EXTRA_ACTIVATION_REQUEST_ID, activationRequestId)
        val interrupt = PendingIntent.getService(
            this,
            2,
            interruptIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this,
            3,
            Intent(this, CombadgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Build from the authoritative snapshot at notification execution time, not from a
        // terminal callback's potentially stale activation or a previously cached state.
        val snapshot = applicationContainer.voiceSessionCoordinator.voiceSnapshot()
        val contentText = when (snapshot.state) {
            VoiceState.STANDBY -> if (snapshot.terminalCause == VoiceTerminalCause.ERROR ||
                snapshot.terminalCause == VoiceTerminalCause.TIMEOUT
            ) {
                getString(R.string.voice_state_error)
            } else {
                getString(R.string.combadge_notification_text)
            }
            VoiceState.LISTENING -> getString(R.string.listening_started)
            VoiceState.PROCESSING -> getString(R.string.voice_state_processing)
            VoiceState.SPEAKING -> getString(R.string.voice_state_speaking)
        }
        return Notification.Builder(this, VoyaNotifications.COMBADGE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_voya_notification)
            .setContentTitle(getString(R.string.combadge_notification_title))
            .setContentText(contentText)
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
        private const val HOST_ID = "combadge-service"
        private const val EXTRA_ACTIVATION_REQUEST_ID = "it.x8k.voya.extra.ACTIVATION_REQUEST_ID"
        private const val NO_ACTIVATION_ID = -1L
        private const val INTERRUPT_URI_PREFIX = "voya://combadge/interrupt/"

        @Volatile
        var isRunning: Boolean = false
            private set
    }
}
