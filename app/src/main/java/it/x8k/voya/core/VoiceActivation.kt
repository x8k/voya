package it.x8k.voya.core

/** The kind of explicit input which created a coordinated voice turn. */
enum class VoiceActivationSource {
    PHONE,
    HEADSET,
    TEXT,
}

/**
 * A capability for one explicit activation. The request identity is deliberately separate from
 * the controller token: BVRA can finish before a controller token exists.
 */
class VoiceActivation internal constructor(
    val hostId: String,
    val requestId: Long,
    val source: VoiceActivationSource,
    internal val registration: VoiceHostRegistration,
    internal val resultCallback: ((VoiceActivation, Boolean) -> Unit)?,
) {
    @Volatile
    var sessionToken: CombadgeController.SessionToken? = null
        internal set

    @Volatile
    var finished: Boolean = false
        internal set

    /** Set when a newer explicit activation supersedes this request. */
    @Volatile
    var replaced: Boolean = false
        internal set

    internal var backstop: VoiceSessionTask? = null
    internal var backstopOwner: Any? = null
    internal var acquisitionPending: Boolean = false
    internal var audioAcquired: Boolean = false
    internal var resultDelivered: Boolean = false

    /** Set only when the controller, rather than a host operation, ended the turn. */
    @Volatile
    var terminalCause: VoiceTerminalCause? = null
        internal set

    val naturalTerminal: Boolean
        get() = terminalCause != null

    /** Failed external cleanup retained for a bounded close() retry. */
    internal var pendingCleanup: (() -> Boolean)? = null

    internal var terminalRequestEpoch: Long? = null
    internal var terminalNotificationClaimed: Boolean = false
    internal var terminalDelivered: Boolean = false

    fun isCurrent(): Boolean = registration.coordinator.isCurrent(this)

    fun interrupt(): Boolean = registration.coordinator.interrupt(this)

    fun detach(): Boolean = registration.coordinator.detach(this)
}

/** A registered host identity. Operations on an old registration cannot acquire a replacement. */
class VoiceHostRegistration internal constructor(
    val hostId: String,
    internal val coordinator: VoiceSessionCoordinator,
    private val listener: VoiceStateListener,
    internal val terminalListener: (VoiceActivation) -> Unit,
) {
    @Volatile
    internal var registered: Boolean = true

    @Volatile
    var currentActivation: VoiceActivation? = null
        internal set

    internal val controllerListener = VoiceStateListener { snapshot ->
        if (registered) {
            listener.onVoiceStateChanged(snapshot)
        }
    }

    val activeActivation: VoiceActivation?
        get() = coordinator.activeActivation

    fun activate(
        source: VoiceActivationSource = VoiceActivationSource.PHONE,
        onResult: (VoiceActivation, Boolean) -> Unit = { _, _ -> },
    ): VoiceActivation? = coordinator.activate(this, source, onResult)

    fun submitText(text: String): VoiceActivation? = coordinator.submitText(this, text)

    fun interrupt(activation: VoiceActivation): Boolean = coordinator.interrupt(activation)

    fun detach(): Boolean = coordinator.detach(this)

    fun snapshot(): VoiceSnapshot = coordinator.voiceSnapshot()
}
