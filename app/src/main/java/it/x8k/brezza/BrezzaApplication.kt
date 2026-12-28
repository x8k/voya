package it.x8k.brezza

import android.app.Application
import android.content.Context
import it.x8k.brezza.assistant.MistralAssistantGatewayProvider
import it.x8k.brezza.assistant.SharedPreferencesMistralSettingsStore
import it.x8k.brezza.core.InMemoryNotificationEventDispatcher
import it.x8k.brezza.core.InMemoryPendingNotificationStore
import it.x8k.brezza.core.NotificationCenter
import it.x8k.brezza.platform.AndroidKeystoreCredentialStore
import it.x8k.brezza.platform.AndroidSpeechOutput
import it.x8k.brezza.platform.AppDirectiveHandler
import it.x8k.brezza.platform.CallConfirmationNotifier
import it.x8k.brezza.platform.ToneAlertPlayer

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val store = InMemoryPendingNotificationStore()
    val dispatcher = InMemoryNotificationEventDispatcher()
    val notificationCenter = NotificationCenter(store, dispatcher, appContext.packageName)
    val credentialStore = AndroidKeystoreCredentialStore(appContext)
    val settingsStore = SharedPreferencesMistralSettingsStore(appContext)
    val gatewayProvider = MistralAssistantGatewayProvider(settingsStore, credentialStore)
    val speechOutput by lazy { AndroidSpeechOutput(appContext) }
    val alertPlayer by lazy { ToneAlertPlayer() }
    val callRequestNotifier by lazy { CallConfirmationNotifier(appContext) }
    val directiveHandler by lazy {
        AppDirectiveHandler(store, speechOutput, callRequestNotifier)
    }
}

class BrezzaApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
