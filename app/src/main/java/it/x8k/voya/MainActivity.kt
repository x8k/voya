package it.x8k.voya

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import it.x8k.voya.combadge.CombadgeService
import it.x8k.voya.core.CombadgeController
import it.x8k.voya.core.IncomingNotification
import it.x8k.voya.platform.AndroidSpeechInput
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var container: AppContainer
    private lateinit var speechInput: AndroidSpeechInput
    private lateinit var controller: CombadgeController
    private lateinit var ioExecutor: ExecutorService
    private lateinit var statusText: TextView
    private lateinit var configurationStatusText: TextView
    private lateinit var latestText: TextView
    private lateinit var combadgeButton: Button
    private lateinit var commandInput: EditText
    private lateinit var notificationListener: (IncomingNotification) -> Unit
    private var pendingPermissionAction: (() -> Unit)? = null
    private val audioTimeout = Runnable {
        val listeningStopped = ::controller.isInitialized && controller.stopListening()
        if (listeningStopped) {
            if (::container.isInitialized) {
                container.bluetoothAudioRouter.release(AUDIO_OWNER)
            }
            if (::statusText.isInitialized) {
                statusText.text = getString(R.string.assistant_timeout)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = (application as VoyaApplication).container
        speechInput = AndroidSpeechInput(this)
        ioExecutor = Executors.newSingleThreadExecutor()
        val mainExecutor = Executor { command -> runOnUiThread(command) }
        controller = CombadgeController(
            speechInput = speechInput,
            gatewayProvider = container.gatewayProvider,
            directiveHandlerFactory = container.directiveHandlerFactory,
            speechOutput = container.speechOutput,
            store = container.store,
            notificationWindow = container.notificationWindow,
            ioExecutor = ioExecutor,
            callbackExecutor = mainExecutor,
            onListeningFinished = {
                if (::combadgeButton.isInitialized) {
                    combadgeButton.removeCallbacks(audioTimeout)
                }
                container.bluetoothAudioRouter.release(AUDIO_OWNER)
            },
        )
        notificationListener = { notification ->
            runOnUiThread { showLatest(notification) }
        }
        container.dispatcher.addListener(notificationListener)
        buildContent()
    }

    override fun onResume() {
        super.onResume()
        combadgeButton.text = getString(
            if (CombadgeService.isRunning) R.string.deactivate_combadge else R.string.activate_combadge,
        )
        updateConfigurationStatus()
        container.store.latest()?.let { showLatest(it.notification) }
    }

    override fun onDestroy() {
        container.dispatcher.removeListener(notificationListener)
        if (::combadgeButton.isInitialized) {
            combadgeButton.removeCallbacks(audioTimeout)
        }
        container.bluetoothAudioRouter.release(AUDIO_OWNER)
        controller.stop()
        speechInput.close()
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != PERMISSIONS_REQUEST) {
            return
        }
        val action = pendingPermissionAction
        pendingPermissionAction = null
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            action?.invoke()
        } else {
            statusText.text = getString(R.string.permissions_denied)
        }
    }

    private fun buildContent() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        layout.addView(TextView(this).apply {
            text = getString(R.string.app_title)
            textSize = 28f
            gravity = Gravity.CENTER
        })
        statusText = TextView(this).apply {
            text = getString(R.string.initial_status)
            textSize = 16f
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, dp(16), 0, dp(16))
        }
        layout.addView(statusText)
        layout.addView(TextView(this).apply {
            text = getString(R.string.barge_in_hint)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(16))
        })
        layout.addView(actionButton(R.string.open_configuration) {
            startActivity(Intent(this, ConfigurationActivity::class.java))
        }.apply { id = R.id.open_configuration_button })
        layout.addView(actionButton(R.string.open_permissions) {
            startActivity(Intent(this, PermissionsActivity::class.java))
        }.apply { id = R.id.open_permissions_button })
        layout.addView(actionButton(R.string.open_app_info) {
            startActivity(Intent(this, AppInfoActivity::class.java))
        }.apply { id = R.id.open_app_info_button })
        configurationStatusText = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(16))
        }
        layout.addView(configurationStatusText)
        combadgeButton = actionButton(R.string.activate_combadge) {
            if (CombadgeService.isRunning) {
                stopService(Intent(this, CombadgeService::class.java))
                combadgeButton.text = getString(R.string.activate_combadge)
            } else {
                withPermissions {
                    startForegroundService(Intent(this, CombadgeService::class.java))
                    combadgeButton.text = getString(R.string.deactivate_combadge)
                    statusText.text = getString(R.string.combadge_started)
                }
            }
        }
        layout.addView(combadgeButton)
        layout.addView(actionButton(R.string.simulate_signal_notification) {
            container.notificationCenter.accept(
                IncomingNotification(
                    id = "demo-${System.currentTimeMillis()}",
                    packageName = "org.thoughtcrime.securesms",
                    title = "Signal",
                    text = "Messaggio di prova: ciao da Voya.",
                    postedAt = System.currentTimeMillis(),
                ),
            )
            statusText.text = getString(R.string.demo_notification_received)
        })
        layout.addView(actionButton(R.string.simulate_combadge_button) {
            withPermissions {
                if (CombadgeService.isRunning) {
                    combadgeButton.removeCallbacks(audioTimeout)
                    startService(
                        Intent(this, CombadgeService::class.java)
                            .setAction(CombadgeService.ACTION_LISTEN),
                    )
                    statusText.text = getString(R.string.listening_started)
                } else {
                    container.bluetoothAudioRouter.acquire(AUDIO_OWNER)
                    if (controller.onCombadgePressed()) {
                        combadgeButton.removeCallbacks(audioTimeout)
                        combadgeButton.postDelayed(audioTimeout, SESSION_TIMEOUT_MS)
                        statusText.text = getString(R.string.listening_started)
                    }
                }
            }
        })
        latestText = TextView(this).apply {
            text = getString(R.string.no_notifications)
            textSize = 16f
            setPadding(0, dp(16), 0, dp(16))
        }
        layout.addView(latestText)
        commandInput = EditText(this).apply {
            hint = getString(R.string.command_hint)
            setSingleLine(true)
        }
        layout.addView(commandInput)
        layout.addView(actionButton(R.string.send_test_command) {
            val command = commandInput.text.toString().trim()
            if (command.isEmpty()) {
                statusText.text = getString(R.string.command_empty)
            } else {
                controller.onTranscript(command)
                statusText.text = getString(R.string.command_sent)
            }
        })
        layout.addView(actionButton(R.string.stop_speaking) {
            controller.interrupt()
            statusText.text = getString(R.string.speaking_stopped)
        }.apply { id = R.id.stop_speaking_button })
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(layout)
        })
    }

    private fun actionButton(label: Int, action: () -> Unit): Button = Button(this).apply {
        text = getString(label)
        setOnClickListener { action() }
    }

    private fun showLatest(notification: IncomingNotification) {
        val read = container.store.latest()?.read == true
        val source = notification.title.ifBlank { notification.packageName }
        val state = getString(
            if (read) R.string.notification_read_state else R.string.notification_unread_state,
        )
        latestText.text = getString(
            R.string.latest_notification_format,
            source,
            notification.packageName,
            state,
        )
    }

    private fun updateConfigurationStatus() {
        val settings = container.settingsStore.load()
        val mode = getString(R.string.config_mistral_enabled)
        val credential = getString(
            if (container.credentialStore.hasCredential()) {
                R.string.config_key_saved_short
            } else {
                R.string.config_key_missing_short
            },
        )
        configurationStatusText.text = getString(
            R.string.configuration_summary,
            settings.modelId,
            mode,
            credential,
        )
    }

    private fun withPermissions(action: () -> Unit) {
        val required = requiredPermissions()
        if (required.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            action()
            return
        }
        pendingPermissionAction = action
        requestPermissions(required, PERMISSIONS_REQUEST)
    }

    private fun requiredPermissions(): Array<String> = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val PERMISSIONS_REQUEST = 42
        const val AUDIO_OWNER = "main-activity"
        const val SESSION_TIMEOUT_MS = 60_000L
    }
}
