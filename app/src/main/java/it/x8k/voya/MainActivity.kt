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
import it.x8k.voya.core.IncomingNotification
import it.x8k.voya.core.NotificationEvent
import it.x8k.voya.core.StoredNotification
import it.x8k.voya.core.VoiceHostRegistration
import it.x8k.voya.core.VoiceState
import it.x8k.voya.core.VoiceStateListener
import it.x8k.voya.core.VoiceSnapshot
import it.x8k.voya.core.VoiceTerminalCause

class MainActivity : Activity() {
    private val hostId = "main-activity-${System.identityHashCode(this)}"
    private lateinit var container: AppContainer
    private lateinit var voiceHost: VoiceHostRegistration
    private lateinit var statusText: TextView
    private lateinit var configurationStatusText: TextView
    private lateinit var latestText: TextView
    private lateinit var combadgeButton: Button
    private lateinit var commandInput: EditText
    private lateinit var notificationListener: (NotificationEvent) -> Unit
    private var pendingPermissionAction: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = (application as VoyaApplication).container
        notificationListener = {
            runOnUiThread { refreshNotifications() }
        }
        buildContent()
        container.dispatcher.addListener(notificationListener)
        voiceHost = container.voiceSessionCoordinator.register(
            hostId = hostId,
            listener = VoiceStateListener {
                // Registration delivers its initial snapshot synchronously, before the property
                // assignment above completes. At every later delivery, read the authoritative
                // state rather than trusting a potentially queued payload.
                if (::voiceHost.isInitialized) {
                    runOnUiThread {
                        if (!isDestroyed) {
                            renderVoiceSnapshot(voiceHost.snapshot())
                        }
                    }
                }
            },
        )
    }

    override fun onResume() {
        super.onResume()
        combadgeButton.text = getString(
            if (CombadgeService.isRunning) R.string.deactivate_combadge else R.string.activate_combadge,
        )
        updateConfigurationStatus()
        refreshNotifications()
        // Registration can deliver its initial snapshot before the host property is assigned.
        // Resume always renders the authoritative current state, including an existing other-host turn.
        renderVoiceSnapshot(voiceHost.snapshot())
    }

    override fun onDestroy() {
        pendingPermissionAction = null
        if (::voiceHost.isInitialized) {
            // Detach is ownership-fenced: destroying a stale home cannot stop another host.
            voiceHost.detach()
        }
        container.dispatcher.removeListener(notificationListener)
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
            id = R.id.main_status_text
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
                    startService(
                        Intent(this, CombadgeService::class.java)
                            .setAction(CombadgeService.ACTION_LISTEN),
                    )
                } else {
                    val activation = voiceHost.activate()
                    if (activation != null) {
                        statusText.text = getString(R.string.listening_started)
                    }
                }
            }
        }.apply { id = R.id.simulate_combadge_button })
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
                // Direct text is an explicit one-shot and uses the same arbitration as PTT.
                val activation = voiceHost.submitText(command)
                if (activation != null) {
                    statusText.text = getString(R.string.command_sent)
                }
            }
        })
        layout.addView(actionButton(R.string.stop_speaking) {
            val activation = voiceHost.currentActivation
            if (activation != null && voiceHost.interrupt(activation)) {
                statusText.text = getString(R.string.speaking_stopped)
            }
        }.apply { id = R.id.stop_speaking_button })
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(layout)
        })
    }

    private fun renderVoiceSnapshot(snapshot: VoiceSnapshot) {
        val active = voiceHost.activeActivation
        if (snapshot.state == VoiceState.STANDBY && active != null) {
            // A replacement can publish a transient standby while its BVRA is being acquired.
            return
        }
        statusText.text = getString(
            when (snapshot.state) {
                VoiceState.STANDBY -> if (snapshot.terminalCause == VoiceTerminalCause.ERROR ||
                    snapshot.terminalCause == VoiceTerminalCause.TIMEOUT
                ) {
                    R.string.voice_state_error
                } else {
                    R.string.voice_state_standby
                }
                VoiceState.LISTENING -> R.string.listening_started
                VoiceState.PROCESSING -> R.string.voice_state_processing
                VoiceState.SPEAKING -> R.string.voice_state_speaking
            },
        )
    }

    private fun actionButton(label: Int, action: () -> Unit): Button = Button(this).apply {
        text = getString(label)
        setOnClickListener { action() }
    }

    private fun refreshNotifications() {
        val latest = container.store.latest()
        if (latest == null) {
            latestText.text = getString(R.string.no_notifications)
            return
        }
        showLatest(latest)
    }

    private fun showLatest(stored: StoredNotification) {
        val notification = stored.notification
        val source = notification.title.ifBlank {
            notification.appLabel.ifBlank { notification.packageName }
        }
        val state = getString(
            if (stored.read) R.string.notification_read_state else R.string.notification_unread_state,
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
    }
}
