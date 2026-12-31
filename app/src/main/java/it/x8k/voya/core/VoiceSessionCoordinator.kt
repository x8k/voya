package it.x8k.voya.core

import java.util.concurrent.Executor

/** Request-scoped BVRA acquisition. Implementations must never let an old request stop a new one. */
interface VoiceSessionAcquisition {
    fun start(requestId: Long, onResult: (Boolean) -> Unit)
    fun stop(requestId: Long)
}

/** The small audio-routing surface needed by the coordinator. */
interface VoiceSessionAudioRouter {
    fun acquire(owner: String)
    fun release(owner: String)
}

/**
 * Application-scoped arbitration around the single [CombadgeController]. The controller remains
 * the turn engine; this class owns host identity and request-fenced BVRA acquisition.
 */
class VoiceSessionCoordinator(
    speechInput: SpeechInput,
    gatewayProvider: AssistantGatewayProvider,
    directiveHandlerFactory: (SpeechOutput) -> DirectiveHandler,
    notificationProcessorFactory: (SpeechOutput) -> NotificationCommandProcessor,
    speechOutput: SpeechOutput,
    store: PendingNotificationStore,
    ioExecutor: Executor,
    notificationExecutor: Executor,
    private val callbackExecutor: Executor,
    searchExecutor: Executor = ioExecutor,
    private val acquisition: VoiceSessionAcquisition? = null,
    private val audioRouter: VoiceSessionAudioRouter? = null,
    private val scheduler: VoiceSessionScheduler? = null,
    /** Deprecated source-compatible alias for the acquisition-only budget. */
    private val backstopMillis: Long? = null,
    private val timeoutPolicy: VoiceTimeoutPolicy = VoiceTimeoutPolicy.DEFAULT,
) {
    val controller: CombadgeController = CombadgeController(
        speechInput = speechInput,
        gatewayProvider = gatewayProvider,
        directiveHandlerFactory = directiveHandlerFactory,
        notificationProcessorFactory = notificationProcessorFactory,
        speechOutput = speechOutput,
        store = store,
        ioExecutor = ioExecutor,
        notificationExecutor = notificationExecutor,
        callbackExecutor = callbackExecutor,
        searchExecutor = searchExecutor,
        scheduler = scheduler,
        timeoutPolicy = timeoutPolicy,
        terminalSessionListener = ::onControllerTerminal,
    )

    /* Serializes controller-changing operations; stateLock never covers external work. */
    private val activationLock = Any()
    private val stateLock = Any()
    private val registrations = mutableMapOf<String, VoiceHostRegistration>()
    private val activations = mutableMapOf<Long, VoiceActivation>()
    private val tokenActivations = mutableMapOf<CombadgeController.SessionToken, VoiceActivation>()
    private var active: VoiceActivation? = null
    private var requestSequence = 0L

    /* Captures a platform terminal which fires before the calling turn can publish its token. */
    private val synchronousTerminalCauses =
        ThreadLocal<MutableMap<CombadgeController.SessionToken, VoiceTerminalCause>?>()

    @Volatile
    private var closed = false

    private val audioOwnerPrefix = "voice-session-${System.identityHashCode(this)}"

    val activeActivation: VoiceActivation?
        get() = synchronized(stateLock) { active }

    fun voiceSnapshot(): VoiceSnapshot = controller.voiceSnapshot()

    fun addVoiceStateListener(listener: VoiceStateListener): VoiceSnapshot =
        controller.addVoiceStateListener(listener)

    fun removeVoiceStateListener(listener: VoiceStateListener) {
        controller.removeVoiceStateListener(listener)
    }

    fun isCurrent(activation: VoiceActivation): Boolean = synchronized(stateLock) {
        isActiveLocked(activation)
    }

    /** Registers a new identity and forwards the controller's immutable snapshots to it. */
    fun register(
        hostId: String,
        listener: VoiceStateListener,
        onTerminal: (VoiceActivation) -> Unit = {},
    ): VoiceHostRegistration {
        val registration = VoiceHostRegistration(hostId, this, listener, onTerminal)
        val previous = synchronized(stateLock) {
            check(!closed) { "VoiceSessionCoordinator is closed" }
            val old = registrations.put(hostId, registration)
            old?.registered = false
            old
        }
        if (previous != null) {
            controller.removeVoiceStateListener(previous.controllerListener)
        }
        controller.addVoiceStateListener(registration.controllerListener)
        return registration
    }

    fun activate(
        registration: VoiceHostRegistration,
        source: VoiceActivationSource = VoiceActivationSource.PHONE,
        onResult: (VoiceActivation, Boolean) -> Unit = { _, _ -> },
    ): VoiceActivation? {
        require(source != VoiceActivationSource.TEXT) { "Text input uses submitText" }
        var result: Boolean? = null
        val activation = synchronized(activationLock) {
            if (!isRegistered(registration)) {
                return@synchronized null
            }
            val previous = synchronized(stateLock) { active }
            // Capture the exact old token before publishing the replacement. No global stop is
            // used: a late operation can therefore never terminate a newer controller turn.
            val previousToken = controller.currentSessionToken()
            val newActivation = synchronized(stateLock) {
                createActivationLocked(registration, source, onResult)
            }
            try {
                // Invalidate the old turn before any new BVRA/audio acquisition. Publishing the
                // new request first also fences reentrant terminal callbacks from the old turn.
                try {
                    if (previousToken != null) {
                        controller.stopSession(previousToken)
                    }
                } finally {
                    // Even a failed platform stop retires the old host and retries its exact
                    // controller/acquisition/route ownership. The exception still fails the new
                    // activation below; it must never strand the previous activation.
                    if (previous != null) {
                        finishActivation(previous, stopController = false)
                    }
                }
                if (!isActive(newActivation)) {
                    return@synchronized newActivation
                }
                if (source == VoiceActivationSource.HEADSET) {
                    synchronized(stateLock) {
                        newActivation.acquisitionPending = true
                    }
                    scheduleAcquisitionBackstop(newActivation)
                }
                if (!isActive(newActivation)) {
                    return@synchronized newActivation
                }
                synchronized(stateLock) {
                    newActivation.audioAcquired = true
                }
                audioRouter?.acquire(audioOwner(newActivation))
                if (!isActive(newActivation)) {
                    return@synchronized newActivation
                }
                when (source) {
                    VoiceActivationSource.HEADSET -> {
                        val starter = acquisition
                        if (starter == null) {
                            finishActivation(newActivation, stopController = false)
                            result = false
                        } else {
                            starter.start(newActivation.requestId) { started ->
                                onAcquisitionResult(newActivation, started)
                            }
                        }
                    }
                    VoiceActivationSource.PHONE -> {
                        result = startControllerTurn(newActivation)
                    }
                    VoiceActivationSource.TEXT -> error("unreachable")
                }
            } catch (_: Exception) {
                if (!newActivation.finished) {
                    finishActivation(newActivation, stopController = true)
                }
                result = false
            }
            newActivation
        } ?: return null
        if (result != null) {
            notifyResult(activation, result)
        }
        return activation
    }

    /**
     * Direct text remains an explicit one-shot. The controller performs admission and replacement
     * atomically; a rejected transcript returns null without touching the current turn or BVRA.
     */
    fun submitText(
        registration: VoiceHostRegistration,
        text: String,
    ): VoiceActivation? = synchronized(activationLock) {
        if (!isRegistered(registration)) {
            return@synchronized null
        }
        val previous = synchronized(stateLock) { active }
        val previousControllerToken = controller.currentSessionToken()
        val requestEpoch = synchronized(stateLock) { requestSequence }
        val terminalCauses = mutableMapOf<CombadgeController.SessionToken, VoiceTerminalCause>()
        val previousCapture = synchronousTerminalCauses.get()
        synchronousTerminalCauses.set(terminalCauses)
        var actionFailed = false
        var previousInvalidated = false
        val token = try {
            controller.onTranscript(text)
        } catch (error: Exception) {
            actionFailed = true
            previousInvalidated = previousControllerToken == null ||
                controller.currentSessionToken() != previousControllerToken
            // Only the failed call can identify its own published token. Reading currentSessionToken
            // here could capture a reentrant winner and let this older operation stop it.
            (error as? CombadgeController.SessionActionException)?.token
        } finally {
            if (previousCapture == null) {
                synchronousTerminalCauses.remove()
            } else {
                synchronousTerminalCauses.set(previousCapture)
            }
        }

        // The request epoch also detects a reentrant activation which already finished and cleared
        // active. Checking only active !== previous would let this older text allocate a newer
        // request and suppress that replacement's terminal callback.
        val replacementWon = synchronized(stateLock) { requestSequence != requestEpoch }
        if (replacementWon) {
            if (token != null) {
                try {
                    controller.stopSession(token)
                } catch (_: Exception) {
                    // The controller retains failed exact-owner cleanup for close().
                }
            }
            return@synchronized null
        }
        if (actionFailed) {
            if (token != null) {
                cleanupFailedToken(token)
            }
            if (previous != null && previousInvalidated) {
                finishActivation(previous, stopController = false)
            }
            return@synchronized null
        }
        if (token == null) {
            return@synchronized null
        }
        val activation = synchronized(stateLock) {
            createActivationLocked(registration, VoiceActivationSource.TEXT) { _, _ -> }
        }
        synchronized(stateLock) {
            activation.sessionToken = token
            tokenActivations[token] = activation
        }
        if (previous != null) {
            // onTranscript already invalidated the old controller turn. Only retire the old
            // host's acquisition/route here; never stop the newly published text token.
            finishActivation(previous, stopController = false)
        }
        reconcileSynchronousTerminal(activation, token, terminalCauses)
        activation
    }

    private fun cleanupFailedToken(token: CombadgeController.SessionToken) {
        repeat(2) {
            try {
                controller.stopSession(token)
                if (!controller.hasPendingCleanup(token)) {
                    return
                }
            } catch (_: Exception) {
                // Retry the same published token once; permanent failures remain controller-owned
                // and are drained by close(), without inventing a newer host activation.
            }
        }
    }

    fun interrupt(activation: VoiceActivation): Boolean = synchronized(activationLock) {
        if (!isActive(activation)) {
            return@synchronized false
        }
        finishActivation(activation, stopController = true)
        true
    }

    /** Detaching a non-owner is only unregistration; it has no controller or audio side effects. */
    fun detach(registration: VoiceHostRegistration): Boolean = detachInternal(registration, null)

    fun detach(activation: VoiceActivation): Boolean =
        detachInternal(activation.registration, activation)

    private fun detachInternal(
        registration: VoiceHostRegistration,
        expected: VoiceActivation?,
    ): Boolean = synchronized(activationLock) {
        val current = synchronized(stateLock) { active }
        if (expected != null && current !== expected) {
            return@synchronized false
        }
        val owned = current?.takeIf { it.registration === registration }
        if (owned != null) {
            finishActivation(owned, stopController = true)
        }
        if (expected == null || owned === expected) {
            unregister(registration)
        }
        owned != null
    }

    /** Application shutdown only. Host destruction always uses detach(), never this method. */
    fun close() {
        synchronized(activationLock) {
            if (closed) {
                val pending = synchronized(stateLock) { activations.values.toList() }
                pending.forEach(::retryPendingCleanup)
                // Failed TEXT operations have no activation-owned plan. Every close must retry the
                // controller's exact-owner drain, including after an earlier global drain failed.
                stopControllerForClose()
                return@synchronized
            }
            closed = true
            val pending = synchronized(stateLock) { activations.values.toList() }
            pending.forEach { activation ->
                if (activation.finished) {
                    retryPendingCleanup(activation)
                } else {
                    finishActivation(
                        activation,
                        stopController = false,
                        stopAcquisition = true,
                        notify = false,
                    )
                }
            }
            stopControllerForClose()
            val currentRegistrations = synchronized(stateLock) { registrations.values.toList() }
            currentRegistrations.forEach(::unregister)
        }
    }

    private fun stopControllerForClose() {
        try {
            controller.stop()
        } catch (_: Exception) {
            // Host unregistration and later close() retries still proceed after platform failure.
        }
    }

    private fun createActivationLocked(
        registration: VoiceHostRegistration,
        source: VoiceActivationSource,
        onResult: (VoiceActivation, Boolean) -> Unit,
    ): VoiceActivation {
        val requestId = ++requestSequence
        val activation = VoiceActivation(
            hostId = registration.hostId,
            requestId = requestId,
            source = source,
            registration = registration,
            resultCallback = onResult,
        )
        activations[requestId] = activation
        active?.replaced = true
        active = activation
        registration.currentActivation = activation
        return activation
    }

    private fun startControllerTurn(activation: VoiceActivation): Boolean {
        val terminalCauses = mutableMapOf<CombadgeController.SessionToken, VoiceTerminalCause>()
        val previousCapture = synchronousTerminalCauses.get()
        synchronousTerminalCauses.set(terminalCauses)
        val token = try {
            controller.onCombadgePressed()
        } catch (error: Exception) {
            // Attach only the token published by this call to the existing activation. A token
            // published by a reentrant replacement belongs to that winner, not to this failure.
            val published = (error as? CombadgeController.SessionActionException)?.token
            if (published != null) {
                val owned = synchronized(stateLock) {
                    when {
                        activation.sessionToken == published -> true
                        isActiveLocked(activation) && activation.sessionToken == null -> {
                            activation.sessionToken = published
                            tokenActivations[published] = activation
                            true
                        }
                        else -> false
                    }
                }
                if (!owned) {
                    // A reentrant interrupt may already have finished this activation while its
                    // token was null. Clean the failed call's exact token anyway; never adopt or
                    // stop whichever newer token happens to be current.
                    cleanupFailedToken(published)
                }
            }
            null
        } finally {
            if (previousCapture == null) {
                synchronousTerminalCauses.remove()
            } else {
                synchronousTerminalCauses.set(previousCapture)
            }
        }
        if (token == null) {
            if (!activation.finished) {
                finishActivation(
                    activation,
                    stopController = activation.sessionToken != null,
                )
            }
            return false
        }
        val controllerToken = controller.currentSessionToken()
        val accepted = synchronized(stateLock) {
            // A synchronous platform may already have completed this exact token naturally. Publish
            // it before reconciling that terminal; a different token is a replacement and still wins.
            if (isActiveLocked(activation) &&
                (controllerToken == token || controllerToken == null)
            ) {
                activation.sessionToken = token
                tokenActivations[token] = activation
                true
            } else {
                false
            }
        }
        if (!accepted) {
            controller.stopSession(token)
            if (!activation.finished) {
                finishActivation(activation, stopController = false)
            }
            return false
        }
        // A fake or a synchronous platform can finish the turn before onCombadgePressed returns.
        reconcileSynchronousTerminal(activation, token, terminalCauses)
        return true
    }

    private fun reconcileSynchronousTerminal(
        activation: VoiceActivation,
        token: CombadgeController.SessionToken,
        terminalCauses: Map<CombadgeController.SessionToken, VoiceTerminalCause>,
    ) {
        if (controller.isCurrentSession(token)) {
            return
        }
        // Prefer the cause captured for this exact token. The snapshot is a fallback for a
        // platform which clears its current token before returning from the synchronous call.
        val cause = terminalCauses[token] ?: controller.voiceSnapshot().terminalCause
        finishActivation(
            activation,
            stopController = false,
            natural = cause != null,
            cause = cause ?: VoiceTerminalCause.COMPLETED,
        )
    }

    private fun onAcquisitionResult(activation: VoiceActivation, started: Boolean) {
        var result: Boolean? = null
        synchronized(activationLock) {
            val (wasPending, task) = synchronized(stateLock) {
                val pending = activation.acquisitionPending
                val capturedTask = activation.backstop
                if (pending) {
                    activation.acquisitionPending = false
                    activation.backstopOwner = null
                }
                activation.backstop = null
                pending to capturedTask
            }
            // Cancel only the task captured with this request identity.
            task?.cancel()
            if (!isActive(activation)) {
                // Clean only the late request. In particular, do not issue a global BVRA stop.
                acquisition?.stop(activation.requestId)
                return@synchronized
            }
            // Duplicate/late results after a successful start must not retire the valid turn.
            if (!wasPending) {
                return@synchronized
            }
            if (started) {
                result = startControllerTurn(activation)
            } else {
                finishActivation(activation, stopController = false)
                result = false
            }
        }
        if (result != null) {
            notifyResult(activation, result)
        }
    }

    private fun onControllerTerminal(
        token: CombadgeController.SessionToken,
        cause: VoiceTerminalCause,
    ) {
        synchronized(activationLock) {
            val activation = synchronized(stateLock) { tokenActivations[token] }
            if (activation == null) {
                synchronousTerminalCauses.get()?.put(token, cause)
                return@synchronized
            }
            finishActivation(activation, stopController = false, natural = true, cause = cause)
        }
    }

    private fun onAcquisitionBackstop(activation: VoiceActivation, owner: Any) {
        var notifyFailure = false
        synchronized(activationLock) {
            val valid = synchronized(stateLock) {
                isActiveLocked(activation) &&
                    activation.acquisitionPending &&
                    activation.backstopOwner === owner &&
                    activation.sessionToken == null
            }
            if (!valid) {
                return@synchronized
            }
            synchronized(stateLock) {
                activation.acquisitionPending = false
                activation.backstopOwner = null
            }
            // finishActivation cancels the exact task, stops only this request and releases only
            // this activation's route. A late BVRA callback subsequently fails isActive().
            finishActivation(activation, stopController = false)
            notifyFailure = true
        }
        if (notifyFailure) {
            notifyResult(activation, false)
        }
    }

    private fun scheduleAcquisitionBackstop(activation: VoiceActivation) {
        val currentScheduler = scheduler ?: return
        val owner = Any()
        val registered = synchronized(stateLock) {
            if (isActiveLocked(activation) && activation.acquisitionPending &&
                activation.backstopOwner == null
            ) {
                activation.backstopOwner = owner
                true
            } else {
                false
            }
        }
        if (!registered) {
            return
        }
        val task = try {
            currentScheduler.schedule(backstopMillis ?: timeoutPolicy.acquisitionMillis) {
                onAcquisitionBackstop(activation, owner)
            }
        } catch (_: Exception) {
            onAcquisitionBackstop(activation, owner)
            return
        }
        val cancel = synchronized(stateLock) {
            if (isActiveLocked(activation) && activation.backstopOwner === owner) {
                activation.backstop = task
                false
            } else {
                true
            }
        }
        // Acquisition may have completed, or its timeout may have fired, while schedule() ran.
        if (cancel) {
            task.cancel()
        }
    }

    /** Marks and cleans exactly one activation; all external calls remain outside stateLock. */
    private fun finishActivation(
        activation: VoiceActivation,
        stopController: Boolean,
        stopAcquisition: Boolean = true,
        notify: Boolean = true,
        natural: Boolean = false,
        cause: VoiceTerminalCause = VoiceTerminalCause.COMPLETED,
    ) {
        val token: CombadgeController.SessionToken?
        val task: VoiceSessionTask?
        val releaseAudio: Boolean
        var deliveryEpoch: Long? = null
        synchronized(stateLock) {
            if (activation.finished) {
                return
            }
            val wasActive = active === activation
            if (natural) {
                activation.terminalCause = cause
            }
            activation.finished = true
            if (wasActive) {
                active = null
            }
            token = activation.sessionToken
            tokenActivations.remove(token)
            task = activation.backstop
            activation.backstop = null
            activation.backstopOwner = null
            activation.acquisitionPending = false
            releaseAudio = activation.audioAcquired
            activation.audioAcquired = false

            // A replacement has already published a newer epoch, so an inactive activation must
            // not emit a terminal event. The execution-time check below is still required for a
            // legitimate terminal which was queued before a replacement was published.
            if (notify && wasActive && activation.requestId == requestSequence &&
                !activation.terminalNotificationClaimed
            ) {
                activation.terminalNotificationClaimed = true
                deliveryEpoch = requestSequence
                activation.terminalRequestEpoch = deliveryEpoch
            }
        }
        val cleanup = CleanupPlan(
            token = token,
            task = task,
            requestId = activation.requestId,
            source = activation.source,
            stopController = stopController,
            stopAcquisition = stopAcquisition,
            releaseAudio = releaseAudio,
            audioOwner = audioOwner(activation),
        )
        if (!cleanup.run(controller, acquisition, audioRouter)) {
            // One immediate bounded retry; a still-failed plan remains owned for close().
            cleanup.run(controller, acquisition, audioRouter)
        }
        synchronized(stateLock) {
            if (cleanup.isDone) {
                activations.remove(activation.requestId)
                activation.pendingCleanup = null
            } else {
                activation.pendingCleanup = {
                    cleanup.run(controller, acquisition, audioRouter)
                }
            }
        }
        val epoch = deliveryEpoch
        if (epoch != null) {
            notifyTerminal(activation, epoch)
        }
        // Convergence is independent of terminal-notification suppression. The payload is read
        // only when this callback executes, after active was cleared and cleanup was dispatched.
        publishCurrentSnapshot(activation)
    }

    private fun retryPendingCleanup(activation: VoiceActivation) = synchronized(activationLock) {
        val cleanup = activation.pendingCleanup ?: return@synchronized
        if (cleanup()) {
            synchronized(stateLock) {
                activations.remove(activation.requestId)
                activation.pendingCleanup = null
            }
        }
    }

    private class CleanupPlan(
        private val token: CombadgeController.SessionToken?,
        private val task: VoiceSessionTask?,
        private val requestId: Long,
        private val source: VoiceActivationSource,
        private val stopController: Boolean,
        private val stopAcquisition: Boolean,
        private val releaseAudio: Boolean,
        private val audioOwner: String,
    ) {
        private var taskDone = task == null
        private var controllerDone = token == null
        private var acquisitionDone = !stopAcquisition || source != VoiceActivationSource.HEADSET
        private var audioDone = !releaseAudio

        val isDone: Boolean
            get() = taskDone && controllerDone && acquisitionDone && audioDone

        fun run(
            controller: CombadgeController,
            acquisition: VoiceSessionAcquisition?,
            audioRouter: VoiceSessionAudioRouter?,
        ): Boolean {
            if (!taskDone) {
                try {
                    task?.cancel()
                    taskDone = true
                } catch (_: Exception) {
                }
            }
            if (!controllerDone) {
                try {
                    if (stopController) {
                        controller.stopSession(token!!)
                    } else {
                        controller.retryPendingSessionCleanup(token!!)
                    }
                    // A cleared token is not proof that its owned platform stop succeeded.
                    controllerDone = !controller.hasPendingCleanup(token!!)
                } catch (_: Exception) {
                }
            }
            if (!acquisitionDone) {
                try {
                    acquisition?.stop(requestId)
                    acquisitionDone = true
                } catch (_: Exception) {
                }
            }
            if (!audioDone) {
                try {
                    audioRouter?.release(audioOwner)
                    audioDone = true
                } catch (_: Exception) {
                }
            }
            return isDone
        }
    }

    private fun publishCurrentSnapshot(activation: VoiceActivation) {
        dispatchCallback {
            synchronized(activationLock) {
                if (!closed) {
                    val targets = synchronized(stateLock) { registrations.values.toList() }
                    targets.forEach { registration ->
                        if (registration.registered) {
                            // Read for each delivery: a host callback may have caused a newer
                            // controller transition since the previous host was notified.
                            val latest = controller.voiceSnapshot()
                            registration.controllerListener.onVoiceStateChanged(
                                latest.withActivationRequestId(activation.requestId),
                            )
                        }
                    }
                }
            }
        }
    }

    private fun notifyTerminal(activation: VoiceActivation, epoch: Long) {
        val registration = activation.registration
        dispatchCallback {
            // Serialize the final check with activation creation. The listener runs outside
            // stateLock, but no newer request can publish between the check and delivery.
            synchronized(activationLock) {
                val deliver = synchronized(stateLock) {
                    if (closed || !registration.registered || !activation.finished ||
                        activation.terminalDelivered || activation.requestId != requestSequence ||
                        activation.terminalRequestEpoch != epoch || epoch != requestSequence
                    ) {
                        false
                    } else {
                        activation.terminalDelivered = true
                        true
                    }
                }
                if (deliver) {
                    registration.terminalListener.invoke(activation)
                }
            }
        }
    }

    private fun notifyResult(activation: VoiceActivation, result: Boolean) {
        val callback = synchronized(stateLock) {
            if (activation.resultDelivered) {
                null
            } else {
                activation.resultDelivered = true
                activation.resultCallback
            }
        } ?: return
        dispatchCallback {
            synchronized(activationLock) {
                val deliver = synchronized(stateLock) {
                    val registration = activation.registration
                    !closed && registration.registered &&
                        registrations[registration.hostId] === registration &&
                        registration.currentActivation === activation &&
                        activation.requestId == requestSequence
                }
                if (deliver) {
                    try {
                        callback(activation, result)
                    } catch (_: Exception) {
                        // Host callbacks cannot undo the coordinator's already-completed cleanup.
                    }
                }
            }
        }
    }

    private fun dispatchCallback(action: () -> Unit) {
        try {
            callbackExecutor.execute {
                try {
                    action()
                } catch (_: Exception) {
                    // Observers are isolated from lifecycle cleanup and other hosts.
                }
            }
        } catch (_: Exception) {
            // A shutting-down callback executor must not strand controller-owned cleanup.
        }
    }

    private fun unregister(registration: VoiceHostRegistration) {
        synchronized(stateLock) {
            registration.registered = false
            if (registrations[registration.hostId] === registration) {
                registrations.remove(registration.hostId)
            }
        }
        controller.removeVoiceStateListener(registration.controllerListener)
    }

    private fun isRegistered(registration: VoiceHostRegistration): Boolean = synchronized(stateLock) {
        !closed && registration.registered && registrations[registration.hostId] === registration
    }

    private fun isActive(activation: VoiceActivation): Boolean = synchronized(stateLock) {
        isActiveLocked(activation)
    }

    private fun isActiveLocked(activation: VoiceActivation): Boolean =
        !closed && !activation.finished && active === activation

    private fun audioOwner(activation: VoiceActivation): String =
        "$audioOwnerPrefix-${activation.requestId}"
}
