package it.x8k.voya

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import it.x8k.voya.assistant.MistralEndpoint
import it.x8k.voya.assistant.MistralModelAdapter
import it.x8k.voya.assistant.MistralModelCatalog
import it.x8k.voya.assistant.MistralModelClient
import it.x8k.voya.assistant.MistralModelOption
import it.x8k.voya.assistant.MistralModelService
import it.x8k.voya.core.AssistantException
import it.x8k.voya.core.CredentialProtection
import it.x8k.voya.core.CredentialStoreException
import it.x8k.voya.core.MistralSettings
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class ConfigurationActivity : Activity() {
    private lateinit var container: AppContainer
    private lateinit var apiKeyInput: EditText
    private lateinit var endpointInput: EditText
    private lateinit var modelSpinner: Spinner
    private lateinit var keyStatusText: TextView
    private lateinit var statusText: TextView
    private lateinit var saveButton: Button
    private lateinit var refreshButton: Button
    private lateinit var testButton: Button
    private lateinit var removeKeyButton: Button
    private var displayedModels = MistralModelCatalog.defaults
    private var selectedModelId = MistralSettings.DEFAULT_MODEL_ID
    private var busy = false
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    internal var modelClientFactory: (String, String) -> MistralModelClient =
        { endpoint, apiKey -> MistralModelService(endpoint, apiKey) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        container = (application as VoyaApplication).container
        val settings = container.settingsStore.load()
        selectedModelId = settings.modelId.trim().ifEmpty { MistralSettings.DEFAULT_MODEL_ID }
        buildContent(settings)
        updateCredentialStatus()
    }

    override fun onResume() {
        super.onResume()
        updateCredentialStatus()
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
        layout.addView(label(R.string.config_api_key))
        keyStatusText = TextView(this).apply {
            textSize = 14f
            setPadding(0, 0, 0, dp(8))
        }
        layout.addView(keyStatusText)
        apiKeyInput = EditText(this).apply {
            id = R.id.config_api_key_input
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
            id = R.id.config_endpoint_input
            hint = getString(R.string.config_endpoint_hint)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(settings.endpoint)
        }
        layout.addView(endpointInput)
        layout.addView(label(R.string.config_model))
        modelSpinner = Spinner(this).apply {
            id = R.id.model_spinner
            prompt = getString(R.string.config_model)
        }
        layout.addView(modelSpinner)
        val initialModels = if (displayedModels.any { it.id == selectedModelId }) {
            displayedModels
        } else {
            displayedModels + MistralModelOption(selectedModelId, selectedModelId)
        }
        showModels(initialModels, selectedModelId)
        modelSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long,
            ) {
                displayedModels.getOrNull(position)?.let { selectedModelId = it.id }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        refreshButton = actionButton(R.string.config_refresh_models) { refreshModels() }.apply {
            id = R.id.config_refresh_button
        }
        layout.addView(refreshButton)
        layout.addView(TextView(this).apply {
            text = getString(R.string.config_security_description)
            textSize = 14f
            setPadding(0, dp(8), 0, dp(16))
        })
        statusText = TextView(this).apply {
            id = R.id.config_status_text
            textSize = 16f
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, dp(8), 0, dp(16))
        }
        layout.addView(statusText)
        saveButton = actionButton(R.string.config_save) { saveConfiguration() }.apply {
            id = R.id.config_save_button
        }
        layout.addView(saveButton)
        testButton = actionButton(R.string.config_test_api) { testApi() }.apply {
            id = R.id.config_test_button
        }
        layout.addView(testButton)
        removeKeyButton = actionButton(R.string.config_remove_key) { removeCredential() }
        layout.addView(removeKeyButton)
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(layout)
        })
    }

    private fun saveConfiguration() {
        val endpoint = validatedEndpoint() ?: return
        val model = selectedModel().trim()
        if (model.isEmpty() || model.length > 200) {
            statusText.text = getString(R.string.config_model_invalid)
            return
        }
        val newCredential = apiKeyInput.text.toString().trim()
        if (newCredential.isEmpty() && !container.credentialStore.hasCredential()) {
            statusText.text = getString(R.string.config_key_required)
            return
        }
        setBusy(true)
        ioExecutor.execute {
            try {
                if (newCredential.isNotEmpty()) {
                    container.credentialStore.writeCredential(newCredential)
                }
                container.settingsStore.save(MistralSettings(endpoint, model))
                onUi {
                    apiKeyInput.text.clear()
                    selectedModelId = model
                    updateCredentialStatus()
                    statusText.text = getString(R.string.config_saved)
                    setBusy(false)
                }
            } catch (error: Exception) {
                showErrorOnUi(error)
            }
        }
    }

    private fun testApi() {
        val endpoint = validatedEndpoint() ?: return
        val model = selectedModel().trim()
        if (model.isEmpty() || model.length > 200) {
            statusText.text = getString(R.string.config_model_invalid)
            return
        }
        val enteredCredential = apiKeyInput.text.toString().trim()
        setBusy(true)
        statusText.text = getString(R.string.config_api_test_running)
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
                val client = modelClientFactory(endpoint, apiKey)
                val modelCount = client.testCredential()
                client.testModel(model)
                onUi {
                    statusText.text = getString(R.string.config_api_test_ok, model, modelCount)
                    setBusy(false)
                }
            } catch (error: Exception) {
                showErrorOnUi(error)
            }
        }
    }

    private fun refreshModels() {
        val endpoint = validatedEndpoint() ?: return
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
                val models = modelClientFactory(endpoint, apiKey).list()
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

    private fun validatedEndpoint(): String? = try {
        MistralEndpoint.validate(endpointInput.text.toString())
    } catch (error: AssistantException) {
        showError(error)
        null
    }

    private fun showModels(models: List<MistralModelOption>, selection: String) {
        val retainedSelection = selection.trim().ifEmpty { selectedModelId }
        displayedModels = if (retainedSelection.isNotEmpty() && models.none { it.id == retainedSelection }) {
            models + MistralModelOption(retainedSelection, retainedSelection)
        } else {
            models
        }
        selectedModelId = retainedSelection.ifEmpty {
            displayedModels.firstOrNull()?.id.orEmpty()
        }
        modelSpinner.adapter = MistralModelAdapter(this, displayedModels)
        val selectedIndex = displayedModels.indexOfFirst { it.id == selectedModelId }
        if (selectedIndex >= 0) {
            modelSpinner.setSelection(selectedIndex)
        }
    }

    private fun selectedModel(): String {
        val selected = displayedModels.getOrNull(modelSpinner.selectedItemPosition)?.id
            ?: (modelSpinner.selectedItem as? MistralModelOption)?.id
        if (!selected.isNullOrBlank()) {
            selectedModelId = selected
        }
        return selectedModelId
    }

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
        saveButton.isEnabled = !value
        refreshButton.isEnabled = !value
        testButton.isEnabled = !value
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
