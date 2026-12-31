package it.x8k.voya

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import it.x8k.voya.assistant.MistralAssistantGatewayProvider
import it.x8k.voya.assistant.MistralConfigurationManager
import it.x8k.voya.assistant.SharedPreferencesMistralSettingsStore
import it.x8k.voya.core.CallConfirmationRegistry
import it.x8k.voya.core.CombadgeController
import it.x8k.voya.core.DirectiveHandler
import it.x8k.voya.core.InMemoryNotificationEventDispatcher
import it.x8k.voya.core.InMemoryPendingNotificationStore
import it.x8k.voya.core.LocalNotificationCommandProcessor
import it.x8k.voya.core.NotificationCenter
import it.x8k.voya.core.NotificationCommandProcessor
import it.x8k.voya.core.NotificationEvent
import it.x8k.voya.core.SpeechOutput
import it.x8k.voya.core.VoiceSessionCoordinator
import it.x8k.voya.core.VoiceSessionScheduler
import it.x8k.voya.core.VoiceSessionTask
import it.x8k.voya.platform.AndroidKeystoreCredentialStore
import it.x8k.voya.platform.AndroidSpeechInput
import it.x8k.voya.platform.AndroidSpeechOutput
import it.x8k.voya.platform.AppDirectiveHandler
import it.x8k.voya.platform.BluetoothAudioRouter
import it.x8k.voya.platform.CallConfirmationNotifier
import it.x8k.voya.platform.HeadsetVoiceSession
import it.x8k.voya.platform.SharedPreferencesCredentialEndpointStore
import it.x8k.voya.platform.ToneAlertPlayer
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class AppContainer internal constructor(
    context: Context,
    private val providedVoiceSessionCoordinator: VoiceSessionCoordinator?,
) {
    constructor(context: Context) : this(context, null)

    private val appContext = context.applicationContext
    val store = InMemoryPendingNotificationStore()
    val dispatcher = InMemoryNotificationEventDispatcher()
    val notificationCenter = NotificationCenter(store, dispatcher, appContext.packageName)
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
    private val bluetoothAudioRouterDelegate = lazy { BluetoothAudioRouter(appContext) }
    val bluetoothAudioRouter by bluetoothAudioRouterDelegate
    val speechOutput by lazy { AndroidSpeechOutput(appContext, bluetoothAudioRouter) }
    val alertPlayer by lazy { ToneAlertPlayer(bluetoothAudioRouter) }
    val callConfirmationRegistry = CallConfirmationRegistry()
    val callRequestNotifier by lazy {
        CallConfirmationNotifier(appContext, callConfirmationRegistry)
    }
    val directiveHandlerFactory: (SpeechOutput) -> DirectiveHandler by lazy {
        { output -> AppDirectiveHandler(output, callRequestNotifier) }
    }
    val notificationProcessorFactory: (SpeechOutput) -> NotificationCommandProcessor by lazy {
        { output ->
            LocalNotificationCommandProcessor(
                store = store,
                output = output,
                onRead = { stored ->
                    dispatcher.dispatch(NotificationEvent.Updated(stored.notification))
                },
            )
        }
    }

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val ioExecutorDelegate = lazy { Executors.newSingleThreadExecutor() }
    private val notificationExecutorDelegate = lazy { Executors.newSingleThreadExecutor() }
    private val searchExecutorDelegate = lazy { Executors.newSingleThreadExecutor() }
    private val speechInputDelegate = lazy { AndroidSpeechInput(appContext) }
    private val headsetVoiceSessionDelegate = lazy {
        HeadsetVoiceSession(appContext, bluetoothAudioRouter)
    }

    val ioExecutor: ExecutorService by ioExecutorDelegate
    val notificationExecutor: ExecutorService by notificationExecutorDelegate
    val searchExecutor: ExecutorService by searchExecutorDelegate
    val speechInput: AndroidSpeechInput by speechInputDelegate
    val headsetVoiceSession: HeadsetVoiceSession by headsetVoiceSessionDelegate
    val mainExecutor: Executor by lazy {
        Executor { command -> mainHandler.post(command) }
    }

    private val voiceSessionCoordinatorDelegate = lazy {
        providedVoiceSessionCoordinator ?: VoiceSessionCoordinator(
            speechInput = speechInput,
            gatewayProvider = gatewayProvider,
            directiveHandlerFactory = directiveHandlerFactory,
            notificationProcessorFactory = notificationProcessorFactory,
            speechOutput = speechOutput,
            store = store,
            ioExecutor = ioExecutor,
            notificationExecutor = notificationExecutor,
            callbackExecutor = mainExecutor,
            searchExecutor = searchExecutor,
            acquisition = headsetVoiceSession,
            audioRouter = bluetoothAudioRouter,
            scheduler = VoiceSessionScheduler { delayMillis, action ->
                val runnable = Runnable { action() }
                mainHandler.postDelayed(runnable, delayMillis)
                VoiceSessionTask { mainHandler.removeCallbacks(runnable) }
            },
        )
    }

    /** The single runtime shared by MainActivity, CombadgeService and AssistantActivity. */
    val voiceSessionCoordinator: VoiceSessionCoordinator by voiceSessionCoordinatorDelegate
    val controller: CombadgeController
        get() = voiceSessionCoordinator.controller

    internal fun close() {
        if (voiceSessionCoordinatorDelegate.isInitialized()) {
            voiceSessionCoordinatorDelegate.value.close()
        }
        if (speechInputDelegate.isInitialized()) {
            speechInputDelegate.value.close()
        }
        if (headsetVoiceSessionDelegate.isInitialized()) {
            headsetVoiceSessionDelegate.value.close()
        }
        if (bluetoothAudioRouterDelegate.isInitialized()) {
            bluetoothAudioRouterDelegate.value.close()
        }
        listOf(
            ioExecutorDelegate,
            notificationExecutorDelegate,
            searchExecutorDelegate,
        ).filter { it.isInitialized() }.forEach { it.value.shutdownNow() }
    }
}

class VoyaApplication : Application() {
    lateinit var container: AppContainer
        internal set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun onTerminate() {
        if (::container.isInitialized) {
            container.close()
        }
        super.onTerminate()
    }
}
