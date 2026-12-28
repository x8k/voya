package it.x8k.brezza

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import it.x8k.brezza.assistant.SettingsAssistantGatewayProvider
import it.x8k.brezza.combadge.CombadgeService
import it.x8k.brezza.core.CombadgeController
import it.x8k.brezza.core.IncomingNotification
import it.x8k.brezza.platform.AndroidSpeechInput
import it.x8k.brezza.platform.AssistantRoleManager
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var container: AppContainer
    private lateinit var speechInput: AndroidSpeechInput
    private lateinit var controller: CombadgeController
    private lateinit var ioExecutor: ExecutorService
    private lateinit var statusText: TextView
    private lateinit var latestText: TextView
    private lateinit var combadgeButton: Button
    private lateinit var assistantRoleButton: Button
    private lateinit var commandInput: EditText
    private lateinit var backendInput: EditText
    private lateinit var demoSwitch: Switch
    private lateinit var notificationListener: (IncomingNotification) -> Unit
    private var pendingPermissionAction: (() -> Unit)? = null
    private val preferences: SharedPreferences by lazy {
        getSharedPreferences(SettingsAssistantGatewayProvider.PREFERENCES_NAME, MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = (application as BrezzaApplication).container
        speechInput = AndroidSpeechInput(this)
        ioExecutor = Executors.newSingleThreadExecutor()
        val mainExecutor = Executor { command -> runOnUiThread(command) }
        controller = CombadgeController(
            speechInput = speechInput,
            gatewayProvider = container.gatewayProvider,
            directiveHandler = container.directiveHandler,
            speechOutput = container.speechOutput,
            store = container.store,
            ioExecutor = ioExecutor,
            callbackExecutor = mainExecutor,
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
        assistantRoleButton.text = getString(
            if (AssistantRoleManager.isHeld(this)) {
                R.string.assistant_role_held
            } else {
                R.string.assistant_role_action
            },
        )
        container.store.latest()?.let { showLatest(it.notification) }
    }

    override fun onDestroy() {
        container.dispatcher.removeListener(notificationListener)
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
            setPadding(0, dp(16), 0, dp(16))
        }
        layout.addView(statusText)
        layout.addView(actionButton(R.string.notifications_permission) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        assistantRoleButton = actionButton(R.string.assistant_role_action) {
            requestAssistantRole()
        }
        layout.addView(assistantRoleButton)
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
                    text = "Messaggio di prova: ciao da Brezza.",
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
                    controller.onCombadgePressed()
                }
                statusText.text = getString(R.string.listening_started)
            }
        })
        layout.addView(actionButton(R.string.read_latest_test) {
            controller.onTranscript(if (container.store.hasUnread()) "leggi" else "Compute leggi")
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
            saveSettings()
            val command = commandInput.text.toString().trim()
            if (command.isEmpty()) {
                statusText.text = getString(R.string.command_empty)
            } else {
                controller.onTranscript(command)
                statusText.text = getString(R.string.command_sent)
            }
        })
        demoSwitch = Switch(this).apply {
            text = getString(R.string.demo_mode)
            isChecked = preferences.getBoolean(SettingsAssistantGatewayProvider.KEY_DEMO_MODE, true)
        }
        layout.addView(demoSwitch)
        backendInput = EditText(this).apply {
            hint = getString(R.string.backend_url_hint)
            setSingleLine(true)
            setText(
                preferences.getString(
                    SettingsAssistantGatewayProvider.KEY_BACKEND_URL,
                    SettingsAssistantGatewayProvider.DEFAULT_BACKEND_URL,
                ),
            )
        }
        layout.addView(backendInput)
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(layout)
        })
    }

    private fun requestAssistantRole() {
        if (AssistantRoleManager.isHeld(this)) {
            statusText.text = getString(R.string.assistant_role_held)
            return
        }
        if (!AssistantRoleManager.isAvailable(this)) {
            statusText.text = getString(R.string.assistant_role_unavailable)
        }
        AssistantRoleManager.request(this)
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

    private fun saveSettings() {
        preferences.edit()
            .putBoolean(SettingsAssistantGatewayProvider.KEY_DEMO_MODE, demoSwitch.isChecked)
            .putString(
                SettingsAssistantGatewayProvider.KEY_BACKEND_URL,
                backendInput.text.toString().trim(),
            )
            .apply()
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val PERMISSIONS_REQUEST = 42
    }
}
