package it.x8k.voya

import android.app.Application
import android.content.Context
import it.x8k.voya.assistant.MistralAssistantGatewayProvider
import it.x8k.voya.assistant.MistralConfigurationManager
import it.x8k.voya.assistant.SharedPreferencesMistralSettingsStore
import it.x8k.voya.core.CallConfirmationRegistry
import it.x8k.voya.core.InMemoryNotificationEventDispatcher
import it.x8k.voya.core.InMemoryPendingNotificationStore
import it.x8k.voya.core.NotificationCenter
import it.x8k.voya.core.NotificationInteractionWindow
import it.x8k.voya.core.DirectiveHandler
import it.x8k.voya.core.SpeechOutput
import it.x8k.voya.platform.AndroidKeystoreCredentialStore
import it.x8k.voya.platform.AndroidSpeechOutput
import it.x8k.voya.platform.AppDirectiveHandler
import it.x8k.voya.platform.BluetoothAudioRouter
import it.x8k.voya.platform.CallConfirmationNotifier
import it.x8k.voya.platform.SharedPreferencesCredentialEndpointStore
import it.x8k.voya.platform.ToneAlertPlayer

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val store = InMemoryPendingNotificationStore()
    val dispatcher = InMemoryNotificationEventDispatcher()
    val notificationCenter = NotificationCenter(store, dispatcher, appContext.packageName)
    val notificationWindow = NotificationInteractionWindow()
    val credentialStore = AndroidKeystoreCredentialStore(appContext)
    val settingsStore = SharedPreferencesMistralSettingsStore(appContext)
    val credentialEndpointStore = SharedPreferencesCredentialEndpointStore(appContext)
    val configurationManager = MistralConfigurationManager(
        settingsStore,
        credentialStore,
        credentialEndpointStore,
        configurationLock = Any(),
    )
    val gatewayProvider = MistralAssistantGatewayProvider(configurationManager)
    val bluetoothAudioRouter by lazy { BluetoothAudioRouter(appContext) }
    val speechOutput by lazy { AndroidSpeechOutput(appContext, bluetoothAudioRouter) }
    val alertPlayer by lazy { ToneAlertPlayer(bluetoothAudioRouter) }
    val callConfirmationRegistry = CallConfirmationRegistry()
    val callRequestNotifier by lazy {
        CallConfirmationNotifier(appContext, callConfirmationRegistry)
    }
    val directiveHandlerFactory: (SpeechOutput) -> DirectiveHandler by lazy {
        { output -> AppDirectiveHandler(store, output, callRequestNotifier) }
    }
}

class VoyaApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
