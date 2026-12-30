package it.x8k.voya

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import it.x8k.voya.core.AssistantContract
import it.x8k.voya.core.CombadgeController
import it.x8k.voya.core.SessionCleanupOwner
import it.x8k.voya.platform.AndroidSpeechInput
import it.x8k.voya.platform.AssistantRoleManager
import it.x8k.voya.platform.HeadsetVoiceSession
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class AssistantActivity : Activity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var container: AppContainer
    private lateinit var speechInput: AndroidSpeechInput
    private lateinit var voiceSession: HeadsetVoiceSession
    private lateinit var controller: CombadgeController
    private lateinit var ioExecutor: ExecutorService
    private lateinit var notificationExecutor: ExecutorService
    private lateinit var searchExecutor: ExecutorService
    private lateinit var statusText: TextView
    private var pendingPermissionAction: (() -> Unit)? = null
    private var timeout: Runnable? = null
    private val sessionCleanupOwner = SessionCleanupOwner()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureLockScreen()
        container = (application as VoyaApplication).container
        buildContent()
        if (!AssistantContract.isActivationAction(intent.action)) {
            finish()
            return
        }
        if (!AssistantRoleManager.isHeld(this)) {
            statusText.text = getString(R.string.assistant_role_required)
            return
        }
        initializeController()
        activate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (AssistantContract.isActivationAction(intent.action) && AssistantRoleManager.isHeld(this)) {
            if (!::controller.isInitialized) {
                initializeController()
            }
            activate()
        }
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

    override fun onDestroy() {
        sessionCleanupOwner.clear()
        cancelTimeout()
        if (::controller.isInitialized) {
            controller.stop()
            speechInput.close()
            voiceSession.close()
            ioExecutor.shutdownNow()
            notificationExecutor.shutdownNow()
            searchExecutor.shutdownNow()
        }
        super.onDestroy()
    }

    private fun initializeController() {
        speechInput = AndroidSpeechInput(this)
        voiceSession = HeadsetVoiceSession(this, container.bluetoothAudioRouter)
        ioExecutor = Executors.newSingleThreadExecutor()
        notificationExecutor = Executors.newSingleThreadExecutor()
        searchExecutor = Executors.newSingleThreadExecutor()
        val mainExecutor = Executor { command -> runOnUiThread(command) }
        controller = CombadgeController(
            speechInput = speechInput,
            gatewayProvider = container.gatewayProvider,
            directiveHandlerFactory = container.directiveHandlerFactory,
            notificationProcessorFactory = container.notificationProcessorFactory,
            speechOutput = container.speechOutput,
            store = container.store,
            ioExecutor = ioExecutor,
            notificationExecutor = notificationExecutor,
            callbackExecutor = mainExecutor,
            searchExecutor = searchExecutor,
            terminalSessionListener = { token ->
                mainHandler.post { finishOwnedSession(token) }
            },
        )
    }

    private fun activate() {
        sessionCleanupOwner.clear()
        cancelTimeout()
        voiceSession.stop()
        withPermissions {
            statusText.text = getString(R.string.assistant_connecting)
            voiceSession.start { started ->
                if (started) {
                    startListening()
                } else {
                    statusText.text = getString(R.string.assistant_bluetooth_error)
                }
            }
        }
    }

    private fun startListening() {
        val token = controller.onCombadgePressed()
        sessionCleanupOwner.replace(token)
        if (token != null) {
            statusText.text = getString(R.string.assistant_listening)
            scheduleTimeout(token)
        } else {
            voiceSession.stop()
        }
    }

    private fun cancelTimeout() {
        timeout?.let(mainHandler::removeCallbacks)
        timeout = null
    }

    private fun scheduleTimeout(token: CombadgeController.SessionToken) {
        cancelTimeout()
        val newTimeout = Runnable {
            if (!sessionCleanupOwner.owns(token)) {
                return@Runnable
            }
            controller.stopSession(token)
            if (finishOwnedSession(token)) {
                statusText.text = getString(R.string.assistant_timeout)
            }
        }
        timeout = newTimeout
        mainHandler.postDelayed(newTimeout, SESSION_TIMEOUT_MS)
    }

    private fun finishOwnedSession(token: CombadgeController.SessionToken): Boolean =
        sessionCleanupOwner.finishIfOwned(token) {
            cancelTimeout()
            if (::voiceSession.isInitialized) {
                voiceSession.stop()
            }
        }

    private fun buildContent() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }
        layout.addView(TextView(this).apply {
            text = getString(R.string.app_title)
            textSize = 26f
            gravity = Gravity.CENTER
        })
        statusText = TextView(this).apply {
            id = R.id.assistant_status_text
            text = getString(R.string.assistant_connecting)
            textSize = 18f
            gravity = Gravity.CENTER
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, 32, 0, 32)
        }
        layout.addView(statusText)
        layout.addView(TextView(this).apply {
            text = getString(R.string.barge_in_hint)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 24)
        })
        layout.addView(Button(this).apply {
            text = getString(R.string.assistant_phone_microphone)
            setOnClickListener {
                if (::controller.isInitialized) {
                    withPermissions {
                        voiceSession.stop()
                        startListening()
                    }
                }
            }
        })
        layout.addView(Button(this).apply {
            text = getString(R.string.assistant_open_main)
            setOnClickListener {
                startActivity(Intent(this@AssistantActivity, MainActivity::class.java))
                finish()
            }
        })
        layout.addView(Button(this).apply {
            id = R.id.assistant_stop_speaking_button
            text = getString(R.string.stop_speaking)
            setOnClickListener {
                if (::controller.isInitialized) {
                    sessionCleanupOwner.clear()
                    controller.interrupt()
                    cancelTimeout()
                    if (::voiceSession.isInitialized) {
                        voiceSession.stop()
                    }
                    statusText.text = getString(R.string.speaking_stopped)
                }
            }
        })
        layout.addView(Button(this).apply {
            text = getString(R.string.assistant_close)
            setOnClickListener {
                sessionCleanupOwner.clear()
                cancelTimeout()
                if (::controller.isInitialized) {
                    controller.interrupt()
                }
                if (::voiceSession.isInitialized) {
                    voiceSession.stop()
                }
                finish()
            }
        })
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(layout)
        })
    }

    private fun configureLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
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

    private companion object {
        const val PERMISSIONS_REQUEST = 43
        const val SESSION_TIMEOUT_MS = 60_000L
    }
}
