package it.x8k.voya

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import it.x8k.voya.platform.AssistantRoleManager

class PermissionsActivity : Activity() {
    private lateinit var statusText: TextView
    private lateinit var assistantRoleButton: Button
    private var pendingPermissionAction: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildContent()
    }

    override fun onResume() {
        super.onResume()
        assistantRoleButton.text = getString(
            if (AssistantRoleManager.isHeld(this)) {
                R.string.assistant_role_held
            } else {
                R.string.assistant_role_action
            },
        )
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
            text = getString(R.string.permissions_title)
            textSize = 28f
            gravity = Gravity.CENTER
        })
        layout.addView(TextView(this).apply {
            text = getString(R.string.permissions_description)
            textSize = 16f
            setPadding(0, dp(16), 0, dp(16))
        })
        layout.addView(actionButton(R.string.runtime_permissions) {
            requestRuntimePermissions()
        }.apply { id = R.id.runtime_permissions_button })
        layout.addView(actionButton(R.string.notifications_permission) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }.apply { id = R.id.notification_settings_button })
        assistantRoleButton = actionButton(R.string.assistant_role_action) {
            requestAssistantRole()
        }.apply { id = R.id.assistant_role_button }
        layout.addView(assistantRoleButton)
        statusText = TextView(this).apply {
            id = R.id.permissions_status_text
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(16))
        }
        layout.addView(statusText)
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(layout)
        })
    }

    private fun requestRuntimePermissions() {
        val required = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val missing = required.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            statusText.text = getString(R.string.permissions_granted)
            return
        }
        pendingPermissionAction = {
            statusText.text = getString(R.string.permissions_granted)
        }
        requestPermissions(missing.toTypedArray(), PERMISSIONS_REQUEST)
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

    private fun actionButton(text: Int, action: () -> Unit): Button = Button(this).apply {
        setText(text)
        setOnClickListener { action() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val PERMISSIONS_REQUEST = 44
    }
}
