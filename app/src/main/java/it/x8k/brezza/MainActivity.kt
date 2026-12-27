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
        combadgeButton.text = if (CombadgeService.isRunning) {
            "Disattiva combadge"
        } else {
            "Attiva combadge"
        }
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
            statusText.text = "Permessi microfono o notifiche negati"
        }
    }

    private fun buildContent() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        layout.addView(TextView(this).apply {
            text = "Brezza Compute"
            textSize = 28f
            gravity = Gravity.CENTER
        })
        statusText = TextView(this).apply {
            text = "Prova la modalità demo oppure collega il backend Mistral"
            textSize = 16f
            setPadding(0, dp(16), 0, dp(16))
        }
        layout.addView(statusText)
        layout.addView(actionButton("Abilita accesso notifiche") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        combadgeButton = actionButton("Attiva combadge") {
            if (CombadgeService.isRunning) {
                stopService(Intent(this, CombadgeService::class.java))
                combadgeButton.text = "Attiva combadge"
            } else {
                withPermissions {
                    startForegroundService(Intent(this, CombadgeService::class.java))
                    combadgeButton.text = "Disattiva combadge"
                    statusText.text = "Combadge attivo; usa Parla nella notifica persistente"
                }
            }
        }
        layout.addView(combadgeButton)
        layout.addView(actionButton("Simula notifica Signal") {
            container.notificationCenter.accept(
                IncomingNotification(
                    id = "demo-${System.currentTimeMillis()}",
                    packageName = "org.thoughtcrime.securesms",
                    title = "Signal",
                    text = "Messaggio di prova: ciao da Brezza.",
                    postedAt = System.currentTimeMillis(),
                ),
            )
            statusText.text = "Notifica demo ricevuta; il contenuto non è stato letto"
        })
        layout.addView(actionButton("Simula pulsante combadge") {
            withPermissions {
                if (CombadgeService.isRunning) {
                    startService(
                        Intent(this, CombadgeService::class.java)
                            .setAction(CombadgeService.ACTION_LISTEN),
                    )
                } else {
                    controller.onCombadgePressed()
                }
                statusText.text = "Ascolto avviato"
            }
        })
        layout.addView(actionButton("Leggi ultima notifica (test)") {
            controller.onTranscript(if (container.store.hasUnread()) "leggi" else "Compute leggi")
        })
        latestText = TextView(this).apply {
            text = "Nessuna notifica ricevuta"
            textSize = 16f
            setPadding(0, dp(16), 0, dp(16))
        }
        layout.addView(latestText)
        commandInput = EditText(this).apply {
            hint = "Compute chiama +39 333 123 4567"
            setSingleLine(true)
        }
        layout.addView(commandInput)
        layout.addView(actionButton("Invia comando di test") {
            saveSettings()
            val command = commandInput.text.toString().trim()
            if (command.isEmpty()) {
                statusText.text = "Inserisci un comando"
            } else {
                controller.onTranscript(command)
                statusText.text = "Comando inviato"
            }
        })
        demoSwitch = Switch(this).apply {
            text = "Demo locale senza Mistral"
            isChecked = preferences.getBoolean(SettingsAssistantGatewayProvider.KEY_DEMO_MODE, true)
        }
        layout.addView(demoSwitch)
        backendInput = EditText(this).apply {
            hint = "URL backend HTTPS o loopback"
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

    private fun actionButton(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }

    private fun showLatest(notification: IncomingNotification) {
        val read = container.store.latest()?.read == true
        latestText.text = "Ultima: ${notification.title.ifBlank { notification.packageName }}\n" +
            "${notification.packageName}\n${if (read) "Letta" else "In attesa: di' leggi"}"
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
