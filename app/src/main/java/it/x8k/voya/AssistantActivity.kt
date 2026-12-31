package it.x8k.voya

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import it.x8k.voya.core.AssistantContract
import it.x8k.voya.core.VoiceActivation
import it.x8k.voya.core.VoiceActivationSource
import it.x8k.voya.core.VoiceHostRegistration
import it.x8k.voya.core.VoiceState
import it.x8k.voya.core.VoiceStateListener
import it.x8k.voya.core.VoiceSnapshot
import it.x8k.voya.core.VoiceTerminalCause
import it.x8k.voya.platform.AssistantRoleManager

class AssistantActivity : Activity() {
    private val hostId = "assistant-activity-${System.identityHashCode(this)}"
    private lateinit var container: AppContainer
    private lateinit var voiceHost: VoiceHostRegistration
    private lateinit var statusText: TextView
    private var pendingPermissionAction: (() -> Unit)? = null
    private var permissionGeneration = 0L
    private var standbyActivation: VoiceActivation? = null
    private var failedActivation: VoiceActivation? = null
    private var inactiveActivation: VoiceActivation? = null
    private var finishRequestedActivation: VoiceActivation? = null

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
        ensureVoiceHost()
        activate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (isFinishing) {
            // onDestroy will detach this host; never start a turn which that detach would kill.
            return
        }
        if (AssistantContract.isActivationAction(intent.action) && AssistantRoleManager.isHeld(this)) {
            ensureVoiceHost()
            // Every explicit intent is a new arbitration request, including repeated PTT/BVRA.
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
        permissionGeneration += 1
        pendingPermissionAction = null
        if (::voiceHost.isInitialized) {
            // Only the current owning registration may stop its turn during destruction.
            voiceHost.detach()
        }
        super.onDestroy()
    }

    private fun ensureVoiceHost() {
        if (::voiceHost.isInitialized) {
            return
        }
        voiceHost = container.voiceSessionCoordinator.register(
            hostId = hostId,
            listener = VoiceStateListener { delivered ->
                if (::voiceHost.isInitialized) {
                    runOnUiThread {
                        if (!isDestroyed) {
                            val current = voiceHost.snapshot()
                            renderVoiceSnapshot(current)
                            val own = voiceHost.currentActivation
                            if (own != null && delivered.activationRequestId == own.requestId) {
                                maybeFinishNatural(own)
                            }
                        }
                    }
                }
            },
            onTerminal = { activation ->
                if (::voiceHost.isInitialized) {
                    runOnUiThread {
                        if (!isDestroyed) {
                            onOwnTerminal(activation)
                        }
                    }
                }
            },
        )
    }

    private fun activate(source: VoiceActivationSource = VoiceActivationSource.HEADSET) {
        val generation = ++permissionGeneration
        standbyActivation = null
        failedActivation = null
        inactiveActivation = null
        withPermissions {
            if (generation != permissionGeneration) {
                return@withPermissions
            }
            statusText.text = getString(R.string.assistant_connecting)
            val activation = voiceHost.activate(source) { activated, started ->
                runOnUiThread {
                    if (isDestroyed ||
                        voiceHost.currentActivation !== activated ||
                        standbyActivation === activated ||
                        (activated.replaced && voiceHost.activeActivation !== activated)
                    ) {
                        return@runOnUiThread
                    }
                    if (started && activated.finished) {
                        // Synchronous terminal rendering owns the final text and finish decision.
                        return@runOnUiThread
                    }
                    if (started) {
                        failedActivation = null
                        // The snapshot is authoritative; this only covers a synchronous start
                        // whose LISTENING notification was delivered before token publication.
                        if (statusText.text.toString() == getString(R.string.assistant_connecting)) {
                            statusText.text = getString(R.string.assistant_listening)
                        }
                    } else {
                        failedActivation = activated
                        statusText.text = getString(
                            if (source == VoiceActivationSource.HEADSET) {
                                R.string.assistant_bluetooth_error
                            } else {
                                R.string.assistant_voice_error
                            },
                        )
                    }
                }
            }
            if (activation == null && generation == permissionGeneration) {
                statusText.text = getString(R.string.assistant_voice_error)
            }
        }
    }

    private fun renderVoiceSnapshot(snapshot: VoiceSnapshot) {
        val own = voiceHost.currentActivation ?: return
        if (standbyActivation === own || failedActivation === own || inactiveActivation === own) {
            return
        }
        val active = voiceHost.activeActivation
        if (active !== own) {
            // A replaced host must never keep session-looking connecting/listening/speaking text.
            // An explicit stop of the still-owning host remains an ordinary standby transition.
            if (own.replaced) {
                showInactive(own)
            } else if (active == null && own.sessionToken != null) {
                showStandby(own)
            }
            return
        }
        if (snapshot.state == VoiceState.STANDBY) {
            if (own.sessionToken != null) {
                if (snapshot.terminalCause == VoiceTerminalCause.ERROR ||
                    snapshot.terminalCause == VoiceTerminalCause.TIMEOUT
                ) {
                    showVoiceError(own)
                } else {
                    showStandby(own)
                }
            }
            return
        }
        // Before BVRA succeeds there is no controller token; do not render an older host's turn.
        if (own.sessionToken == null) {
            statusText.text = getString(R.string.assistant_connecting)
            return
        }
        statusText.text = getString(
            when (snapshot.state) {
                VoiceState.STANDBY -> R.string.assistant_standby
                VoiceState.LISTENING -> R.string.assistant_listening
                VoiceState.PROCESSING -> R.string.assistant_processing
                VoiceState.SPEAKING -> R.string.assistant_speaking
            },
        )
    }

    private fun onOwnTerminal(activation: VoiceActivation) {
        if (voiceHost.currentActivation !== activation) {
            // A repeated onNewIntent has already published a replacement activation.
            return
        }
        if (activation.naturalTerminal && activation.sessionToken != null) {
            // Handle the real turn before the acquisition-failure branch: renderVoiceSnapshot may
            // already have marked this same activation as a voice error.
            maybeFinishNatural(activation)
            return
        }
        if (inactiveActivation === activation) {
            return
        }
        if (failedActivation === activation) {
            statusText.text = getString(
                if (activation.source == VoiceActivationSource.HEADSET) {
                    R.string.assistant_bluetooth_error
                } else {
                    R.string.assistant_voice_error
                },
            )
            return
        }
        // BVRA/acquisition failures have no real turn to finish. Their result callback keeps the
        // error visible instead of replacing it with a session-looking standby window.
        if (activation.sessionToken == null) {
            return
        }
        if (voiceHost.activeActivation == null) {
            showStandby(activation)
        }
    }

    private fun maybeFinishNatural(activation: VoiceActivation) {
        if (finishRequestedActivation === activation || isFinishing ||
            failedActivation === activation || voiceHost.currentActivation !== activation ||
            activation.sessionToken == null || !activation.naturalTerminal
        ) {
            return
        }
        if (activation.terminalCause != VoiceTerminalCause.COMPLETED) {
            showVoiceError(activation)
            return
        }
        // Both terminal delivery and convergence publication may observe the same natural end.
        // Claim it before calling finish so the second route cannot finish the activity again.
        finishRequestedActivation = activation
        showStandby(activation)
        finish()
    }

    private fun showVoiceError(activation: VoiceActivation) {
        if (inactiveActivation === activation) {
            inactiveActivation = null
        }
        if (failedActivation === activation) {
            return
        }
        failedActivation = activation
        statusText.text = getString(R.string.assistant_voice_error)
    }

    private fun showStandby(activation: VoiceActivation) {
        if (inactiveActivation === activation) {
            inactiveActivation = null
        }
        if (standbyActivation === activation) {
            return
        }
        standbyActivation = activation
        statusText.text = getString(R.string.assistant_standby)
    }

    private fun showInactive(activation: VoiceActivation) {
        if (inactiveActivation === activation) {
            return
        }
        inactiveActivation = activation
        statusText.text = getString(R.string.assistant_inactive)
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
            id = R.id.assistant_phone_microphone_button
            text = getString(R.string.assistant_phone_microphone)
            setOnClickListener {
                if (::voiceHost.isInitialized) {
                    activate(VoiceActivationSource.PHONE)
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
                if (::voiceHost.isInitialized) {
                    // Capture the handle so a stale callback cannot interrupt a replacement.
                    val activation = voiceHost.currentActivation
                    if (activation != null && voiceHost.interrupt(activation)) {
                        // Also covers tokenless BVRA pending, which has no controller snapshot
                        // capable of driving the connecting text to standby on its own.
                        showStandby(activation)
                    }
                }
            }
        })
        layout.addView(Button(this).apply {
            text = getString(R.string.assistant_close)
            setOnClickListener {
                if (::voiceHost.isInitialized) {
                    voiceHost.detach()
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
    }
}
