package it.x8k.brezza

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import it.x8k.brezza.assistant.MistralEndpoint
import it.x8k.brezza.assistant.MistralModelCatalog
import it.x8k.brezza.assistant.MistralModelOption
import it.x8k.brezza.assistant.MistralModelService
import it.x8k.brezza.core.AssistantException
import it.x8k.brezza.core.CredentialProtection
import it.x8k.brezza.core.CredentialStoreException
import it.x8k.brezza.core.MistralSettings
import it.x8k.brezza.platform.AssistantRoleManager
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class ConfigurationActivity : Activity() {
    private lateinit var container: AppContainer
    private lateinit var apiKeyInput: EditText
    private lateinit var endpointInput: EditText
    private lateinit var modelSpinner: Spinner
    private lateinit var demoSwitch: Switch
    private lateinit var keyStatusText: TextView
    private lateinit var statusText: TextView
    private lateinit var saveButton: Button
    private lateinit var refreshButton: Button
    private lateinit var removeKeyButton: Button
    private lateinit var assistantRoleButton: Button
    private var displayedModels = MistralModelCatalog.defaults
    private var selectedModelId = MistralSettings.DEFAULT_MODEL_ID
    private var busy = false
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        container = (application as BrezzaApplication).container
        val settings = container.settingsStore.load()
        selectedModelId = settings.modelId
        buildContent(settings)
        updateCredentialStatus()
    }

    override fun onResume() {
        super.onResume()
        updateCredentialStatus()
        assistantRoleButton.text = getString(
            if (AssistantRoleManager.isHeld(this)) {
                R.string.assistant_role_held
            } else {
                R.string.assistant_role_action
            },
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::apiKeyInput.isInitialized) {
            apiKeyInput.text.clear()
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        if (::apiKeyInput.isInitialized) {
            apiKeyInput.text.clear()
        }
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun buildContent(settings: MistralSettings) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        layout.addView(TextView(this).apply {
            text = getString(R.string.configuration_title)
            textSize = 28f
            gravity = Gravity.CENTER
        })
        layout.addView(TextView(this).apply {
            text = getString(R.string.configuration_description)
            textSize = 16f
            setPadding(0, dp(16), 0, dp(16))
        })
        layout.addView(actionButton(R.string.notifications_permission) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        assistantRoleButton = actionButton(R.string.assistant_role_action) {
            requestAssistantRole()
        }
        layout.addView(assistantRoleButton)
        layout.addView(label(R.string.config_api_key))
        keyStatusText = TextView(this).apply {
            textSize = 14f
            setPadding(0, 0, 0, dp(8))
        }
        layout.addView(keyStatusText)
        apiKeyInput = EditText(this).apply {
            hint = getString(R.string.config_api_key_hint)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        layout.addView(apiKeyInput)
        layout.addView(label(R.string.config_endpoint))
        endpointInput = EditText(this).apply {
            hint = getString(R.string.config_endpoint_hint)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(settings.endpoint)
        }
        layout.addView(endpointInput)
        layout.addView(label(R.string.config_model))
        modelSpinner = Spinner(this).apply {
            prompt = getString(R.string.config_model)
        }
        layout.addView(modelSpinner)
        val initialModels = if (displayedModels.any { it.id == selectedModelId }) {
            displayedModels
        } else {
            displayedModels + MistralModelOption(selectedModelId, selectedModelId)
        }
        showModels(initialModels, selectedModelId)
        refreshButton = actionButton(R.string.config_refresh_models) { refreshModels() }
        layout.addView(refreshButton)
        demoSwitch = Switch(this).apply {
            text = getString(R.string.demo_mode)
            isChecked = settings.demoMode
            setPadding(0, dp(16), 0, dp(16))
        }
        layout.addView(demoSwitch)
        layout.addView(TextView(this).apply {
            text = getString(R.string.config_security_description)
            textSize = 14f
            setPadding(0, dp(8), 0, dp(16))
        })
        statusText = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(16))
        }
        layout.addView(statusText)
        saveButton = actionButton(R.string.config_save) { saveConfiguration() }
        layout.addView(saveButton)
        removeKeyButton = actionButton(R.string.config_remove_key) { removeCredential() }
        layout.addView(removeKeyButton)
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

    private fun saveConfiguration() {
        val endpoint = try {
            MistralEndpoint.validate(endpointInput.text.toString())
        } catch (error: AssistantException) {
            showError(error)
            return
        }
        val modelId = selectedModel()
        val newCredential = apiKeyInput.text.toString().trim()
        val demoMode = demoSwitch.isChecked
        if (!demoMode && newCredential.isEmpty() && !container.credentialStore.hasCredential()) {
            statusText.text = getString(R.string.config_key_required)
            return
        }
        setBusy(true)
        ioExecutor.execute {
            try {
                if (newCredential.isNotEmpty()) {
                    container.credentialStore.writeCredential(newCredential)
                }
                container.settingsStore.save(MistralSettings(endpoint, modelId, demoMode))
                onUi {
                    apiKeyInput.text.clear()
                    selectedModelId = modelId
                    updateCredentialStatus()
                    statusText.text = getString(R.string.config_saved)
                    setBusy(false)
                }
            } catch (error: Exception) {
                showErrorOnUi(error)
            }
        }
    }

    private fun refreshModels() {
        val endpoint = try {
            MistralEndpoint.validate(endpointInput.text.toString())
        } catch (error: AssistantException) {
            showError(error)
            return
        }
        val enteredCredential = apiKeyInput.text.toString().trim()
        val selection = selectedModel()
        setBusy(true)
        ioExecutor.execute {
            try {
                val apiKey = enteredCredential.ifEmpty {
                    container.credentialStore.readCredential().orEmpty()
                }
                if (apiKey.isBlank()) {
                    throw AssistantException(
                        "Missing Mistral credential",
                        getString(R.string.config_key_required),
                    )
                }
                val models = MistralModelService(endpoint, apiKey).list()
                onUi {
                    showModels(models, selection)
                    statusText.text = getString(R.string.config_models_updated)
                    setBusy(false)
                }
            } catch (error: Exception) {
                showErrorOnUi(error)
            }
        }
    }

    private fun removeCredential() {
        setBusy(true)
        ioExecutor.execute {
            try {
                container.credentialStore.clearCredential()
                onUi {
                    apiKeyInput.text.clear()
                    updateCredentialStatus()
                    statusText.text = getString(R.string.config_key_removed)
                    setBusy(false)
                }
            } catch (error: Exception) {
                showErrorOnUi(error)
            }
        }
    }

    private fun showModels(models: List<MistralModelOption>, selection: String) {
        displayedModels = models
        selectedModelId = if (models.any { it.id == selection }) {
            selection
        } else {
            models.firstOrNull()?.id ?: selection
        }
        val labels = displayedModels.map { option ->
            if (option.label == option.id) option.id else "${option.label}\n${option.id}"
        }
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            labels,
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        modelSpinner.adapter = adapter
        val selectedIndex = displayedModels.indexOfFirst { it.id == selectedModelId }
        if (selectedIndex >= 0) {
            modelSpinner.setSelection(selectedIndex)
        }
    }

    private fun selectedModel(): String =
        displayedModels.getOrNull(modelSpinner.selectedItemPosition)?.id ?: selectedModelId

    private fun updateCredentialStatus() {
        keyStatusText.text = when (container.credentialStore.protection()) {
            CredentialProtection.NOT_CONFIGURED -> getString(R.string.config_key_not_configured)
            CredentialProtection.ANDROID_KEYSTORE -> getString(R.string.config_key_protected_keystore)
            CredentialProtection.STRONGBOX -> getString(R.string.config_key_protected_strongbox)
        }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        apiKeyInput.isEnabled = !value
        endpointInput.isEnabled = !value
        modelSpinner.isEnabled = !value
        demoSwitch.isEnabled = !value
        saveButton.isEnabled = !value
        refreshButton.isEnabled = !value
        removeKeyButton.isEnabled = !value
    }

    private fun showError(error: Exception) {
        statusText.text = when (error) {
            is AssistantException -> error.userMessage ?: getString(R.string.config_operation_error)
            is CredentialStoreException -> getString(R.string.config_credential_error)
            else -> getString(R.string.config_operation_error)
        }
    }

    private fun showErrorOnUi(error: Exception) {
        onUi {
            showError(error)
            setBusy(false)
        }
    }

    private fun onUi(action: () -> Unit) {
        runOnUiThread {
            if (!isDestroyed) {
                action()
            }
        }
    }

    private fun label(text: Int): TextView = TextView(this).apply {
        setText(text)
        textSize = 18f
        setPadding(0, dp(16), 0, dp(8))
    }

    private fun actionButton(text: Int, action: () -> Unit): Button = Button(this).apply {
        setText(text)
        setOnClickListener { if (!busy) action() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
