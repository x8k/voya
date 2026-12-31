package it.x8k.voya.core

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private typealias TimeoutKind = VoiceTimeoutManager.TimeoutKind
private typealias ProcessingKind = VoiceTimeoutManager.ProcessingKind
private typealias TimeoutRegistration = VoiceTimeoutManager.TimeoutRegistration

private fun SpeechResult.terminalCause(): VoiceTerminalCause =
    if (this == SpeechResult.ERROR) VoiceTerminalCause.ERROR else VoiceTerminalCause.COMPLETED

class CombadgeController(
    private val speechInput: SpeechInput,
    private val gatewayProvider: AssistantGatewayProvider,
    directiveHandlerFactory: (SpeechOutput) -> DirectiveHandler,
    notificationProcessorFactory: (SpeechOutput) -> NotificationCommandProcessor,
    private val speechOutput: SpeechOutput,
    private val store: PendingNotificationStore,
    private val policy: VoiceCommandPolicy = VoiceCommandPolicy(),
    private val ioExecutor: Executor,
    private val notificationExecutor: Executor,
    private val callbackExecutor: Executor,
    private val searchExecutor: Executor = ioExecutor,
    private val conversationHistory: ConversationHistory = ConversationHistory(),
    scheduler: VoiceSessionScheduler? = null,
    timeoutPolicy: VoiceTimeoutPolicy = VoiceTimeoutPolicy.DEFAULT,
    private val terminalSessionListener: (SessionToken, VoiceTerminalCause) -> Unit = { _, _ -> },
) {
    class SessionToken internal constructor(internal val id: Long) {
        override fun equals(other: Any?): Boolean =
            this === other || (other is SessionToken && id == other.id)

        override fun hashCode(): Int = id.hashCode()
    }

    /** Identifies the token published by the failed call, never whichever session is current now. */
    class SessionActionException(
        val token: SessionToken?,
        cause: Throwable,
    ) : Exception(cause)

    private class PlatformCleanupException(cause: Throwable) :
        IllegalStateException(cause.message, cause)

    private class PendingActionsException(
        val failures: List<Throwable>,
    ) : IllegalStateException(failures.first().message, failures.first())

    private data class NotificationLease(val token: SessionToken, val execution: Long)

    private data class SearchExchange(val query: String, val answer: String)

    private data class StateSnapshot(
        val version: Long = 0L,
        val currentSession: SessionToken? = null,
        val speechGeneration: Int = 0,
        val notificationSequence: Long = 0L,
        val listening: Boolean = false,
        val speaking: Boolean = false,
        val bargeInListening: Boolean = false,
        val bargeInTriggered: Boolean = false,
        val bargeInSuppressed: Boolean = false,
        val awaitingFreshPtt: Boolean = false,
        val terminalCause: VoiceTerminalCause? = null,
        val observationVersion: Long = 0L,
    )

    private enum class InputPurpose {
        COMMAND,
        BARGE_IN,
    }

    private data class InputLease(
        val owner: Any,
        val token: SessionToken,
        val generation: Int,
        val execution: Long,
        val purpose: InputPurpose,
        val snapshotVersion: Long,
    )

    private data class OutputLease(
        val owner: Any,
        val token: SessionToken,
        val generation: Int,
        val execution: Long,
        val terminal: Boolean,
        val endSessionOnCompletion: Boolean,
        val preserveBargeInInput: Boolean = false,
        val snapshotVersion: Long,
    )

    private val stateLock = Any()
    private val timeoutManager = VoiceTimeoutManager(scheduler, stateLock, timeoutPolicy)
    private val sessionSequence = AtomicLong(0L)
    private var notificationLease: NotificationLease? = null

    @Volatile
    private var stateSnapshot = StateSnapshot()

    @Volatile
    private var activeInputLease: InputLease? = null

    @Volatile
    private var activeOutputLease: OutputLease? = null

    private class PendingCleanup<T>(
        val lease: T,
        val stop: (Any) -> Unit,
    ) {
        var inFlight: Boolean = true
        var started: Boolean = false
    }

    /* Failed platform stops remain owned after their lease/token has been invalidated. */
    private val pendingInputCleanup = mutableMapOf<Any, PendingCleanup<InputLease>>()
    private val pendingOutputCleanup = mutableMapOf<Any, PendingCleanup<OutputLease>>()

    private val voiceDispatcher = VoiceStateDispatcher(
        stateLock = stateLock,
        currentVersion = { stateSnapshot.observationVersion },
    )

    /** Side effects which must not run while stateLock is held. */
    private inner class PendingActions : VoiceTimeoutManager.PendingActionSink {
        private val actions = mutableListOf<() -> Unit>()
        private val cleanupRegistrations = mutableListOf<PendingCleanup<*>>()

        override fun add(action: () -> Unit) {
            actions.add(action)
        }

        fun trackCleanup(pending: PendingCleanup<*>) {
            cleanupRegistrations.add(pending)
        }

        fun abortPendingCleanups() {
            cleanupRegistrations.forEach { pending ->
                synchronized(stateLock) {
                    if (!pending.started) {
                        pending.inFlight = false
                    }
                }
            }
        }

        fun run() {
            val batch = actionBatch.get()
            if (batch != null && batch !== this) {
                batch.actions.addAll(actions)
                return
            }
            var index = 0
            val failures = mutableListOf<Throwable>()
            while (index < actions.size) {
                try {
                    actions[index]()
                } catch (error: Throwable) {
                    failures += error
                }
                index += 1
            }
            // Every owner/action is attempted. Preserve the first exception for existing callers,
            // but retain the complete drained set so recovery cannot misclassify mixed failures.
            if (failures.size == 1) {
                throw failures[0]
            }
            if (failures.size > 1) {
                val first = failures[0]
                first.addSuppressed(PendingActionsException(failures))
                throw first
            }
        }
    }

    /* Defers raw work when legacy directive code validates and runs synchronously under lock. */
    private val actionBatch = ThreadLocal<PendingActions?>()
    private val observationBatch = ThreadLocal<PendingActions?>()

    private fun batchActions(actions: PendingActions, block: () -> Unit) {
        val previous = actionBatch.get()
        actionBatch.set(actions)
        try {
            block()
        } finally {
            if (previous == null) {
                actionBatch.remove()
            } else {
                actionBatch.set(previous)
            }
        }
    }

    private fun <T> withStateTransition(
        actions: PendingActions,
        block: () -> T,
    ): T {
        val previous = observationBatch.get()
        observationBatch.set(actions)
        try {
            return synchronized(stateLock) {
                block()
            }
        } catch (error: Throwable) {
            /* A transition which never reaches actions.run() must leave its queued stops retryable. */
            actions.abortPendingCleanups()
            throw error
        } finally {
            if (previous == null) {
                observationBatch.remove()
            } else {
                observationBatch.set(previous)
            }
        }
    }

    private fun StateSnapshot.toVoiceSnapshot(): VoiceSnapshot {
        val voiceState = when {
            currentSession == null -> VoiceState.STANDBY
            speaking -> VoiceState.SPEAKING
            listening -> VoiceState.LISTENING
            else -> VoiceState.PROCESSING
        }
        return VoiceSnapshot(voiceState, currentSession, observationVersion, terminalCause)
    }

    /**
     * Publishes an immutable snapshot atomically. The version is a dispatch epoch: barge-in-only
     * recognizer changes retain it so they do not revoke the TTS lease which owns the recognizer.
     * Owner identity still retires each replaced recognizer. All other lease-invalidating
     * transitions advance it. Public observation has a separate revision because a barge-in can
     * change the host-visible state without advancing the lease epoch.
     */
    private fun publishLocked(
        advanceVersion: Boolean = true,
        update: (StateSnapshot) -> StateSnapshot,
    ) {
        val current = stateSnapshot
        val currentPublic = current.toVoiceSnapshot()
        val updated = update(current)
        if (updated == current) {
            return
        }
        val published = updated.copy(
            version = if (advanceVersion) current.version + 1L else current.version,
            observationVersion = current.observationVersion,
        )
        if (published.toVoiceSnapshot() == currentPublic) {
            stateSnapshot = published
            return
        }
        val observed = published.copy(observationVersion = current.observationVersion + 1L)
        stateSnapshot = observed
        val batch = observationBatch.get() ?: actionBatch.get()
        batch?.add {
            voiceDispatcher.offer(observed.toVoiceSnapshot())
        }
    }

    fun voiceSnapshot(): VoiceSnapshot = synchronized(stateLock) {
        stateSnapshot.toVoiceSnapshot()
    }

    fun currentVoiceState(): VoiceState = voiceSnapshot().state

    /** Registers a listener and queues the current snapshot without calling it under stateLock. */
    fun addVoiceStateListener(listener: VoiceStateListener): VoiceSnapshot =
        voiceDispatcher.addListener(listener) { stateSnapshot.toVoiceSnapshot() }

    fun removeVoiceStateListener(listener: VoiceStateListener) {
        voiceDispatcher.removeListener(listener)
    }

    /* Lock-free platform fences: volatile snapshot/owner reads only, never stateLock or calls. */
    private fun inputFence(lease: InputLease): Boolean {
        val ownerBefore = activeInputLease?.owner
        val snapshotBefore = stateSnapshot
        val ownerAfter = activeInputLease?.owner
        val snapshotAfter = stateSnapshot
        return ownerBefore === lease.owner &&
            ownerAfter === lease.owner &&
            (lease.purpose == InputPurpose.BARGE_IN ||
                snapshotBefore.version == snapshotAfter.version) &&
            inputLeaseMatches(snapshotAfter, lease)
    }

    private fun inputLeaseMatches(snapshot: StateSnapshot, lease: InputLease): Boolean =
        snapshot.currentSession == lease.token &&
            snapshot.notificationSequence == lease.execution &&
            !snapshot.awaitingFreshPtt &&
            when (lease.purpose) {
                InputPurpose.COMMAND ->
                    snapshot.version == lease.snapshotVersion &&
                        snapshot.speechGeneration == lease.generation &&
                        snapshot.listening
                // Barge-in belongs to the session execution, not to one output chunk. Exact owner
                // identity plus token/execution still revoke it on replacement or a new command.
                InputPurpose.BARGE_IN -> snapshot.bargeInListening
            }

    private fun outputFence(lease: OutputLease): Boolean {
        val ownerBefore = activeOutputLease?.owner
        val snapshotBefore = stateSnapshot
        val ownerAfter = activeOutputLease?.owner
        val snapshotAfter = stateSnapshot
        return ownerBefore === lease.owner &&
            ownerAfter === lease.owner &&
            snapshotBefore.version == snapshotAfter.version &&
            outputLeaseMatches(snapshotAfter, lease)
    }

    private fun outputLeaseMatches(snapshot: StateSnapshot, lease: OutputLease): Boolean =
        snapshot.version == lease.snapshotVersion &&
            snapshot.currentSession == lease.token &&
            snapshot.speechGeneration == lease.generation &&
            snapshot.notificationSequence == lease.execution &&
            snapshot.speaking &&
            snapshot.awaitingFreshPtt == lease.terminal

    /** Captures and clears exactly the active input lease; a late stop cannot hit its replacement. */
    private fun stopInputLocked(actions: PendingActions): InputLease? {
        val lease = activeInputLease ?: return null
        activeInputLease = null
        timeoutManager.cancelInputLocked(lease.owner, actions)
        registerPendingCleanup(pendingInputCleanup, lease.owner, lease, actions) { owner ->
            speechInput.stopOwned(owner)
        }
        return lease
    }

    /** Timeout/failure cleanup releases the exact recognizer, not only its listening callback. */
    private fun cancelInputLocked(actions: PendingActions): InputLease? {
        val lease = activeInputLease ?: return null
        activeInputLease = null
        timeoutManager.cancelInputLocked(lease.owner, actions)
        registerPendingCleanup(pendingInputCleanup, lease.owner, lease, actions) { owner ->
            speechInput.cancelOwned(owner)
        }
        return lease
    }

    private fun <T> registerPendingCleanup(
        map: MutableMap<Any, PendingCleanup<T>>,
        owner: Any,
        lease: T,
        actions: PendingActions,
        stop: (Any) -> Unit,
    ) {
        val pending = PendingCleanup(lease, stop)
        map[owner] = pending
        actions.trackCleanup(pending)
        actions.add { runPendingCleanup(map, owner, pending) }
    }

    private fun <T> runPendingCleanup(
        map: MutableMap<Any, PendingCleanup<T>>,
        owner: Any,
        pending: PendingCleanup<T>,
    ) {
        synchronized(stateLock) {
            if (map[owner] !== pending || !pending.inFlight || pending.started) {
                return
            }
            pending.started = true
        }
        try {
            pending.stop(owner)
            synchronized(stateLock) {
                if (map[owner] === pending) {
                    map.remove(owner)
                }
            }
        } catch (error: Throwable) {
            synchronized(stateLock) { pending.inFlight = false }
            if (error is Exception) {
                throw PlatformCleanupException(error)
            }
            throw error
        }
    }

    private fun <T> retryPendingCleanupLocked(
        map: MutableMap<Any, PendingCleanup<T>>,
        token: SessionToken?,
        tokenOf: (T) -> SessionToken,
        actions: PendingActions,
    ): Boolean {
        var found = false
        map.entries.filter {
            !it.value.inFlight && (token == null || tokenOf(it.value.lease) == token)
        }.forEach { entry ->
            // Mark before queueing so another cleanup thread cannot duplicate this exact action.
            entry.value.inFlight = true
            entry.value.started = false
            found = true
            val owner = entry.key
            val pending = entry.value
            actions.add { runPendingCleanup(map, owner, pending) }
        }
        return found
    }

    private fun retryPendingCleanupLocked(
        token: SessionToken?,
        actions: PendingActions,
    ): Boolean {
        val input = retryPendingCleanupLocked(
            pendingInputCleanup,
            token,
            { it.token },
            actions,
        )
        val output = retryPendingCleanupLocked(
            pendingOutputCleanup,
            token,
            { it.token },
            actions,
        )
        return input || output
    }

    private fun retireInputLocked(lease: InputLease, actions: PendingActions): Boolean {
        val active = activeInputLease ?: return false
        if (active.owner !== lease.owner) {
            return false
        }
        activeInputLease = null
        timeoutManager.cancelInputLocked(lease.owner, actions)
        return true
    }

    /** Captures and clears exactly the active output lease; owner mismatch is a platform no-op. */
    private fun stopOutputLocked(actions: PendingActions): OutputLease? {
        val lease = activeOutputLease ?: return null
        activeOutputLease = null
        timeoutManager.cancelOutputLocked(lease.owner, actions)
        registerPendingCleanup(pendingOutputCleanup, lease.owner, lease, actions) { owner ->
            speechOutput.stopOwned(owner)
        }
        return lease
    }

    private fun retireOutputLocked(lease: OutputLease, actions: PendingActions): Boolean {
        val active = activeOutputLease ?: return false
        if (active.owner !== lease.owner) {
            return false
        }
        activeOutputLease = null
        timeoutManager.cancelOutputLocked(lease.owner, actions)
        return true
    }

    private fun scheduleInputLocked(
        token: SessionToken,
        purpose: InputPurpose,
        actions: PendingActions,
    ): InputLease {
        stopInputLocked(actions)
        val snapshot = stateSnapshot
        val lease = InputLease(
            owner = Any(),
            token = token,
            generation = snapshot.speechGeneration,
            execution = snapshot.notificationSequence,
            purpose = purpose,
            snapshotVersion = snapshot.version,
        )
        activeInputLease = lease
        if (purpose == InputPurpose.COMMAND) {
            timeoutManager.armCommandLocked(
                owner = lease.owner,
                token = lease.token,
                generation = lease.generation,
                execution = lease.execution,
                kind = TimeoutKind.COMMAND_INITIAL,
                actions = actions,
                onFire = { onCommandInputTimeout(it, lease) },
            )
        }
        actions.add { dispatchInput(lease) }
        return lease
    }

    private fun dispatchInput(lease: InputLease) {
        when (lease.purpose) {
            InputPurpose.COMMAND -> {
                try {
                    speechInput.startOwned(
                        owner = lease.owner,
                        fence = { inputFence(lease) },
                        onTranscript = { transcript ->
                            runInputCallback(lease) { completeCommand(lease, transcript) }
                        },
                        onPartialTranscript = {
                            runInputCallback(lease) { onCommandSpeechStarted(lease) }
                        },
                        onError = { runInputCallback(lease) { failCommand(lease) } },
                        onBeginningOfSpeech = {
                            runInputCallback(lease) { onCommandSpeechStarted(lease) }
                        },
                        onEndOfSpeech = {
                            runInputCallback(lease) { onCommandEndOfSpeech(lease) }
                        },
                    )
                } catch (_: Exception) {
                    runInputCallback(lease) { failCommand(lease) }
                }
            }
            InputPurpose.BARGE_IN -> {
                try {
                    speechInput.startOwned(
                        owner = lease.owner,
                        fence = { inputFence(lease) },
                        onTranscript = { transcript ->
                            runBargeInCallback(lease) { onBargeInTranscript(lease, transcript) }
                        },
                        onPartialTranscript = { transcript ->
                            runBargeInCallback(lease) { onBargeInPartial(lease, transcript) }
                        },
                        onError = { runBargeInCallback(lease) { onBargeInError(lease) } },
                    )
                } catch (_: Exception) {
                    runBargeInCallback(lease) { onBargeInError(lease) }
                }
            }
        }
    }

    /** Contains platform callback failures and retires only the callback's own session. */
    private fun runInputCallback(lease: InputLease, block: () -> Unit) {
        try {
            block()
        } catch (_: Exception) {
            failInputCallback(lease)
        }
    }

    /** Only cleanup-only failure sets preserve TTS; any work failure terminates exactly. */
    private fun runBargeInCallback(lease: InputLease, block: () -> Unit) {
        try {
            block()
        } catch (error: Exception) {
            if (hasNonPlatformActionFailure(error)) {
                // Processor/provider/follow-up failures take precedence even when a platform
                // cleanup failed earlier in the same drain and became the first exception.
                failInputCallback(lease)
            } else {
                try {
                    // Cleanup-only set: retry exact pending owners without clearing token or TTS.
                    retryPendingSessionCleanup(lease.token)
                } catch (_: Exception) {
                    // Permanent failures remain exact-owned for a later retry/close.
                }
            }
        }
    }

    private fun hasNonPlatformActionFailure(error: Throwable): Boolean =
        hasNonPlatformActionFailure(error, mutableListOf())

    private fun hasNonPlatformActionFailure(
        error: Throwable,
        visited: MutableList<Throwable>,
    ): Boolean {
        if (visited.any { it === error }) {
            return false
        }
        visited += error
        return when (error) {
            is PlatformCleanupException -> error.suppressed.any {
                hasNonPlatformActionFailure(it, visited)
            }
            is PendingActionsException -> error.failures.any {
                hasNonPlatformActionFailure(it, visited)
            } || error.suppressed.any { hasNonPlatformActionFailure(it, visited) }
            else -> true
        }
    }

    private fun failInputCallback(lease: InputLease) {
        val actions = PendingActions()
        try {
            val cleared = withStateTransition(actions) {
                val snapshot = stateSnapshot
                if (snapshot.currentSession != lease.token) {
                    // A reentrant replacement owns its token and terminal; never clear it here.
                    return@withStateTransition false
                }
                // Preparation may already have advanced generation/execution. The exact token is
                // the ownership fence; current values describe the turn being retired right now.
                clearSessionLocked(
                    token = lease.token,
                    generation = snapshot.speechGeneration,
                    notificationExecution = snapshot.notificationSequence,
                    actions = actions,
                    requireFreshPtt = false,
                    cause = VoiceTerminalCause.ERROR,
                    cancelInput = true,
                )
            }
            if (cleared) {
                // This emits ERROR in finally even when an owned platform stop fails.
                finishTerminalCleanup(
                    lease.token,
                    actions,
                    cleared = true,
                    cause = VoiceTerminalCause.ERROR,
                )
            }
        } catch (_: Exception) {
            // Platform callbacks must not crash the host. Failed exact owners remain retryable by
            // stopSession(retry)/close(); a winning clear has already emitted its terminal cause.
        }
    }

    private fun onCommandSpeechStarted(lease: InputLease) {
        val actions = PendingActions()
        withStateTransition(actions) {
            if (lease.purpose != InputPurpose.COMMAND || !inputFence(lease)) {
                return@withStateTransition
            }
            timeoutManager.commandSpeechStartedLocked(
                owner = lease.owner,
                token = lease.token,
                generation = lease.generation,
                execution = lease.execution,
                actions = actions,
                onFire = { onCommandInputTimeout(it, lease) },
            )
        }
        actions.run()
    }

    private fun onCommandEndOfSpeech(lease: InputLease) {
        val actions = PendingActions()
        withStateTransition(actions) {
            if (lease.purpose != InputPurpose.COMMAND || !inputFence(lease)) {
                return@withStateTransition
            }
            timeoutManager.commandEndOfSpeechLocked(
                owner = lease.owner,
                token = lease.token,
                generation = lease.generation,
                execution = lease.execution,
                actions = actions,
                onFire = { onCommandInputTimeout(it, lease) },
            )
        }
        actions.run()
    }

    /**
     * Holds a synchronous terminal callback until dispatch returns. Asynchronous callbacks clear
     * directly. Every result carries the exact output lease which created this call.
     */
    private inner class TerminalCall(private val lease: OutputLease) {
        private val lock = Any()
        private val once = AtomicBoolean(false)
        private var callActive = true
        private var pendingResult: SpeechResult? = null

        fun onResult(result: SpeechResult, accepted: Boolean) {
            if (!accepted || !once.compareAndSet(false, true)) {
                return
            }
            val clearNow = synchronized(lock) {
                if (callActive) {
                    pendingResult = result
                    false
                } else {
                    true
                }
            }
            if (clearNow) {
                clearTerminalSession(lease, result.terminalCause())
            }
        }

        fun finishCall() {
            val result = synchronized(lock) {
                callActive = false
                val pending = pendingResult
                pendingResult = null
                pending
            }
            if (result != null) {
                clearTerminalSession(lease, result.terminalCause())
            }
        }
    }

    private val sessionSpeechOutput = object : SpeechOutput {
        override fun speak(text: String) {
            speakChecked(text, onStart = {}, onComplete = {})
        }

        override fun speak(text: String, onStart: () -> Unit, onFinish: () -> Unit) {
            speakChecked(text, onStart) { onFinish() }
        }

        override fun speakChecked(
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            val actions = PendingActions()
            val immediateResult = withStateTransition(actions) {
                val token = stateSnapshot.currentSession
                    ?: return@withStateTransition SpeechResult.STOPPED
                if (stateSnapshot.awaitingFreshPtt) {
                    return@withStateTransition SpeechResult.STOPPED
                }
                speakWithBargeInLocked(
                    text = text,
                    token = token,
                    onStart = onStart,
                    onComplete = onComplete,
                    actions = actions,
                    endSessionOnCompletion = true,
                )
            }
            if (immediateResult != null) {
                actions.add { onComplete(immediateResult) }
            }
            actions.run()
        }

        override fun stop() = interrupt()
    }

    /** Notification chunks retain the session/execution lease which created their batch. */
    private val notificationSpeechOutput = object : SpeechOutput {
        override fun speak(text: String) {
            speakChecked(text, onStart = {}, onComplete = {})
        }

        override fun speak(text: String, onStart: () -> Unit, onFinish: () -> Unit) {
            speakChecked(text, onStart) { onFinish() }
        }

        override fun speakChecked(
            text: String,
            onStart: () -> Unit,
            onComplete: (SpeechResult) -> Unit,
        ) {
            val actions = PendingActions()
            val immediateResult = withStateTransition(actions) {
                val lease = notificationLease
                    ?: return@withStateTransition SpeechResult.STOPPED
                val snapshot = stateSnapshot
                if (snapshot.currentSession != lease.token ||
                    snapshot.notificationSequence != lease.execution ||
                    snapshot.awaitingFreshPtt
                ) {
                    return@withStateTransition SpeechResult.STOPPED
                }
                speakWithBargeInLocked(
                    text = text,
                    token = lease.token,
                    onStart = onStart,
                    onComplete = onComplete,
                    actions = actions,
                    sanitize = false,
                    endSessionOnCompletion = false,
                    preserveBargeInInput = true,
                )
            }
            if (immediateResult != null) {
                actions.add { onComplete(immediateResult) }
            }
            actions.run()
        }

        override fun stop() = interrupt()
    }

    private val notificationProcessor = notificationProcessorFactory(notificationSpeechOutput)
    private val directiveHandler = directiveHandlerFactory(sessionSpeechOutput)

    fun onCombadgePressed(): SessionToken? {
        var publishedToken: SessionToken? = null
        try {
            val actions = PendingActions()
            val token = withStateTransition(actions) {
                startSessionLocked(actions).also { publishedToken = it }
            }
            actions.run()
            return token
        } catch (error: Exception) {
            throw SessionActionException(publishedToken, error)
        }
    }

    private fun startSessionLocked(actions: PendingActions): SessionToken {
        timeoutManager.cancelAllLocked(actions)
        stateSnapshot.currentSession?.let(conversationHistory::clear)
        val token = SessionToken(sessionSequence.incrementAndGet())
        val snapshot = stateSnapshot
        val generation = snapshot.speechGeneration + 1
        val notificationExecution = snapshot.notificationSequence + 1L
        // Replace the complete turn in one publication so old callbacks lose every fence at once.
        publishLocked {
            it.copy(
                currentSession = token,
                speechGeneration = generation,
                notificationSequence = notificationExecution,
                listening = true,
                speaking = false,
                bargeInListening = false,
                bargeInTriggered = false,
                bargeInSuppressed = false,
                awaitingFreshPtt = false,
                terminalCause = null,
            )
        }
        notificationLease = null
        actions.add { cancelNotificationProcessor(notificationExecution) }
        stopInputLocked(actions)
        stopOutputLocked(actions)
        scheduleInputLocked(token, InputPurpose.COMMAND, actions)
        return token
    }

    private fun completeCommand(lease: InputLease, transcript: String) {
        val actions = PendingActions()
        val accepted = withStateTransition(actions) {
            if (lease.purpose != InputPurpose.COMMAND || !inputFence(lease)) {
                return@withStateTransition false
            }
            // Keep the exact lease until plan selection: terminal feedback must stop it before TTS.
            timeoutManager.cancelInputLocked(lease.owner, actions)
            publishLocked { it.copy(listening = false) }
            val terminal = handleTranscriptLocked(transcript, lease.token, actions)
            if (!terminal) {
                retireInputLocked(lease, actions)
            }
            true
        }
        if (accepted) {
            actions.run()
        }
    }

    private fun failCommand(lease: InputLease) {
        val actions = PendingActions()
        val accepted = withStateTransition(actions) {
            if (lease.purpose != InputPurpose.COMMAND || !inputFence(lease)) {
                return@withStateTransition false
            }
            failCommandLocked(lease, actions)
        }
        if (accepted) {
            actions.run()
        }
    }

    private fun failCommandLocked(lease: InputLease, actions: PendingActions): Boolean {
        timeoutManager.cancelInputLocked(lease.owner, actions)
        // Every caller has just proven inputFence(lease) under this same lock, so this captures
        // and releases that exact owner rather than merely retiring a potentially recording input.
        cancelInputLocked(actions)
        publishLocked { it.copy(listening = false) }
        val requestGeneration = stateSnapshot.speechGeneration
        val notificationExecution = stateSnapshot.notificationSequence
        actions.add {
            speak(
                "Non ho capito. Riprova.",
                lease.token,
                requestGeneration,
                notificationExecution,
            )
        }
        return true
    }

    private fun onCommandInputTimeout(
        registration: TimeoutRegistration,
        lease: InputLease,
    ) {
        val actions = PendingActions()
        val accepted = withStateTransition(actions) {
            if (!timeoutManager.isActive(registration)) {
                return@withStateTransition false
            }
            if (lease.purpose != InputPurpose.COMMAND || !inputFence(lease)) {
                timeoutManager.cancelLocked(registration, actions)
                return@withStateTransition false
            }
            // The timeout and a final/error callback linearize here, not in task.cancel().
            failCommandLocked(lease, actions)
        }
        if (accepted) {
            actions.run()
        }
    }

    fun onTranscript(transcript: String): SessionToken? {
        var publishedToken: SessionToken? = null
        try {
            val actions = PendingActions()
            val token = withStateTransition(actions) {
                val snapshot = stateSnapshot
                if (snapshot.awaitingFreshPtt) {
                    // Rejected text must not advance the epoch or disturb terminal feedback.
                    return@withStateTransition null
                }
                timeoutManager.cancelAllLocked(actions)
                if (snapshot.listening) {
                    publishLocked { it.copy(listening = false) }
                }
                if (snapshot.listening || snapshot.speaking || snapshot.bargeInListening) {
                    resetSpeechLocked(actions)
                } else {
                    publishLocked {
                        it.copy(speechGeneration = it.speechGeneration + 1)
                    }
                }
                stateSnapshot.currentSession?.let(conversationHistory::clear)
                val newToken = SessionToken(sessionSequence.incrementAndGet())
                publishedToken = newToken
                publishLocked {
                    it.copy(
                        currentSession = newToken,
                        bargeInSuppressed = false,
                        terminalCause = null,
                    )
                }
                handleTranscriptLocked(transcript, newToken, actions)
                newToken
            }
            actions.run()
            return token
        } catch (error: Exception) {
            throw SessionActionException(publishedToken, error)
        }
    }

    /** Automatic barge-in is speak-only; fresh PTT and direct text retain full commands. */
    private fun handleTranscriptLocked(
        transcript: String,
        token: SessionToken,
        actions: PendingActions,
        automaticFollowUp: Boolean = false,
    ): Boolean {
        if (stateSnapshot.currentSession != token) {
            return false
        }
        val notificationExecution = stateSnapshot.notificationSequence + 1L
        publishLocked { it.copy(notificationSequence = notificationExecution) }
        notificationLease = null
        return when (val command = policy.evaluate(transcript)) {
            is VoiceCommand.Assistant -> {
                val requestGeneration = stateSnapshot.speechGeneration
                actions.add {
                    cancelNotificationProcessor(notificationExecution)
                    interpret(
                        command.command,
                        token,
                        requestGeneration,
                        notificationExecution,
                        speakOnly = automaticFollowUp,
                    )
                }
                false
            }
            is VoiceCommand.Search -> {
                val requestGeneration = stateSnapshot.speechGeneration
                actions.add {
                    cancelNotificationProcessor(notificationExecution)
                    interpretSearch(
                        command.query,
                        token,
                        requestGeneration,
                        notificationExecution,
                    )
                }
                false
            }
            VoiceCommand.RequestCommand -> {
                val requestGeneration = stateSnapshot.speechGeneration
                actions.add {
                    cancelNotificationProcessor(notificationExecution)
                    speak(
                        "Dimmi il comando.",
                        token,
                        requestGeneration,
                        notificationExecution,
                    )
                }
                false
            }
            VoiceCommand.ReadActiveNotifications -> {
                if (automaticFollowUp) {
                    rejectAutomaticNotificationLocked(token, notificationExecution, actions)
                } else {
                    presentNotificationPreparationLocked(
                        notificationProcessor.prepareActiveNotifications(),
                        token,
                        notificationExecution,
                        actions,
                    )
                }
            }
            is VoiceCommand.ReadNotification -> {
                if (automaticFollowUp) {
                    rejectAutomaticNotificationLocked(token, notificationExecution, actions)
                } else {
                    presentNotificationPreparationLocked(
                        notificationProcessor.prepareReadNotification(command.query),
                        token,
                        notificationExecution,
                        actions,
                    )
                }
            }
            VoiceCommand.InvalidNotification -> {
                if (automaticFollowUp) {
                    rejectAutomaticNotificationLocked(token, notificationExecution, actions)
                } else {
                    executeNotificationPlanLocked(
                        notificationProcessor.invalidNotification(),
                        token,
                        notificationExecution,
                        actions,
                    )
                }
            }
        }
    }

    private fun rejectAutomaticNotificationLocked(
        token: SessionToken,
        notificationExecution: Long,
        actions: PendingActions,
    ): Boolean {
        val requestGeneration = stateSnapshot.speechGeneration
        actions.add {
            cancelNotificationProcessor(notificationExecution)
            speak(
                "Per leggere le notifiche, premi PTT.",
                token,
                requestGeneration,
                notificationExecution,
            )
        }
        return false
    }

    /** Ready plans publish now; only immutable snapshots are deferred with their input lease. */
    private fun presentNotificationPreparationLocked(
        preparation: NotificationPreparation,
        token: SessionToken,
        notificationExecution: Long,
        actions: PendingActions,
    ): Boolean {
        if (preparation is NotificationPreparation.Ready) {
            return executeNotificationPlanLocked(
                preparation.plan,
                token,
                notificationExecution,
                actions,
            )
        }
        val inputLease = activeInputLease
        val requestGeneration = stateSnapshot.speechGeneration
        actions.add {
            scheduleNotificationPlan(
                preparation,
                token,
                requestGeneration,
                notificationExecution,
                inputLease,
            )
        }
        return true
    }

    /** Formatting is isolated from gateway work and cooperatively cancelled when stale. */
    private fun scheduleNotificationPlan(
        preparation: NotificationPreparation,
        token: SessionToken,
        requestGeneration: Int,
        notificationExecution: Long,
        inputLease: InputLease?,
    ) {
        val fence = { isCurrentNotificationExecution(token, notificationExecution) }
        notificationExecutor.execute {
            if (!fence()) return@execute
            val armed = armProcessingTimeout(
                token,
                requestGeneration,
                notificationExecution,
                ProcessingKind.NOTIFICATION,
            )
            if (!armed || !fence()) return@execute
            try {
                val plan = notificationProcessor.format(preparation, fence)
                callbackExecutor.execute {
                    publishNotificationPlan(
                        preparation,
                        plan,
                        token,
                        notificationExecution,
                        inputLease,
                    )
                }
            } catch (_: SpeechProcessingCancelled) {
                // Interrupt and replacement intentionally cancel preparation without publication.
            }
        }
    }

    private fun isCurrentNotificationExecution(
        token: SessionToken,
        notificationExecution: Long,
    ): Boolean {
        val snapshot = stateSnapshot
        return snapshot.currentSession == token &&
            snapshot.notificationSequence == notificationExecution
    }

    /** Republish only the original snapshot, and only if it is still current and unique. */
    private fun publishNotificationPlan(
        preparation: NotificationPreparation,
        plan: NotificationSpeechPlan,
        token: SessionToken,
        notificationExecution: Long,
        inputLease: InputLease?,
    ) {
        val actions = PendingActions()
        withStateTransition(actions) {
            if (!isCurrentNotificationExecution(token, notificationExecution)) {
                return@withStateTransition
            }
            val currentPlan = if (notificationProcessor.revalidate(preparation)) {
                plan
            } else {
                notificationProcessor.invalidNotification()
            }
            val terminal = executeNotificationPlanLocked(
                currentPlan,
                token,
                notificationExecution,
                actions,
            )
            if (!terminal && inputLease != null) {
                retireInputLocked(inputLease, actions)
            }
        }
        actions.run()
    }

    fun interrupt() {
        val actions = PendingActions()
        withStateTransition(actions) {
            stopInternalLocked(stopSharedOutput = true, actions = actions)
        }
        actions.run()
    }

    fun stop() {
        val actions = PendingActions()
        withStateTransition(actions) {
            // Global shutdown also drains older failed owners before stopping the current lease.
            retryPendingCleanupLocked(token = null, actions = actions)
            stopInternalLocked(
                stopSharedOutput = stateSnapshot.speaking,
                actions = actions,
            )
        }
        actions.run()
    }

    fun currentSessionToken(): SessionToken? = synchronized(stateLock) {
        stateSnapshot.currentSession
    }

    fun isCurrentSession(token: SessionToken): Boolean = synchronized(stateLock) {
        stateSnapshot.currentSession == token
    }

    fun stopSession(token: SessionToken): Boolean {
        val actions = PendingActions()
        val stopped = withStateTransition(actions) {
            if (stateSnapshot.currentSession == token) {
                stopInternalLocked(
                    stopSharedOutput = stateSnapshot.speaking,
                    actions = actions,
                )
                true
            } else {
                // The token may already be cleared after a platform failure. Retry only the exact
                // retained owners for this token; never stop whichever session is current now.
                retryPendingCleanupLocked(token, actions)
            }
        }
        if (stopped) {
            actions.run()
        }
        return stopped
    }

    /** Retries failed platform cleanup without stopping a currently valid session. */
    fun retryPendingSessionCleanup(token: SessionToken): Boolean {
        val actions = PendingActions()
        val found = withStateTransition(actions) {
            retryPendingCleanupLocked(token, actions)
        }
        if (found) {
            actions.run()
        }
        return found
    }

    fun hasPendingCleanup(token: SessionToken): Boolean = synchronized(stateLock) {
        pendingInputCleanup.values.any { it.lease.token == token } ||
            pendingOutputCleanup.values.any { it.lease.token == token }
    }

    private fun stopInternalLocked(stopSharedOutput: Boolean, actions: PendingActions) {
        timeoutManager.cancelAllLocked(actions)
        val snapshot = stateSnapshot
        snapshot.currentSession?.let(conversationHistory::clear)
        val wasSpeaking = snapshot.speaking
        val generation = snapshot.speechGeneration + 1
        val notificationExecution = snapshot.notificationSequence + 1L
        publishLocked {
            it.copy(
                currentSession = null,
                speechGeneration = generation,
                notificationSequence = notificationExecution,
                listening = false,
                speaking = false,
                bargeInListening = false,
                bargeInTriggered = false,
                bargeInSuppressed = false,
                terminalCause = null,
            )
        }
        notificationLease = null
        actions.add { cancelNotificationProcessor(notificationExecution) }
        stopInputLocked(actions)
        if (stopSharedOutput || wasSpeaking || activeOutputLease != null) {
            stopOutputLocked(actions)
        }
    }

    private fun resetSpeechLocked(actions: PendingActions) {
        timeoutManager.cancelAllLocked(actions)
        val snapshot = stateSnapshot
        val generation = snapshot.speechGeneration + 1
        val notificationExecution = snapshot.notificationSequence + 1L
        publishLocked {
            it.copy(
                speechGeneration = generation,
                notificationSequence = notificationExecution,
                speaking = false,
                bargeInListening = false,
                bargeInTriggered = false,
            )
        }
        notificationLease = null
        actions.add { cancelNotificationProcessor(notificationExecution) }
        stopInputLocked(actions)
        stopOutputLocked(actions)
    }

    private fun executeNotificationPlanLocked(
        plan: NotificationSpeechPlan,
        token: SessionToken,
        notificationExecution: Long,
        actions: PendingActions,
    ): Boolean {
        if (plan.requireFreshPtt) {
            val generation = stateSnapshot.speechGeneration + 1
            publishLocked {
                it.copy(
                    speechGeneration = generation,
                    listening = false,
                    speaking = false,
                    bargeInListening = false,
                    bargeInTriggered = false,
                    awaitingFreshPtt = true,
                )
            }
            val sanitized = SpeechTextSanitizer.sanitize(
                text = plan.utterances.firstOrNull().orEmpty(),
            )
            actions.add { cancelNotificationProcessor(notificationExecution) }
            if (sanitized.isEmpty()) {
                actions.add {
                    clearTerminalSession(token, generation, notificationExecution)
                }
            } else {
                val lease = createOutputLeaseLocked(
                    token = token,
                    generation = generation,
                    terminal = true,
                    actions = actions,
                )
                val call = TerminalCall(lease)
                actions.add { dispatchTerminal(lease, sanitized, call) }
            }
            return true
        }
        actions.add {
            executeNotificationPlan(plan, token, notificationExecution)
        }
        return false
    }

    /**
     * Lease publication and sequencer admission are separately fenced. The sequencer rechecks the
     * volatile request identity inside its own lock, so stale work cannot overtake a replacement
     * and no controller lock is held while a consumer barrier waits for a final callback.
     */
    private fun executeNotificationPlan(
        plan: NotificationSpeechPlan,
        token: SessionToken,
        notificationExecution: Long,
    ) {
        if (!notificationRequestFence(token, notificationExecution)) {
            return
        }
        notificationProcessor.cancelPending {
            notificationRequestFence(token, notificationExecution)
        }
        val leased = synchronized(stateLock) {
            val snapshot = stateSnapshot
            if (snapshot.currentSession != token ||
                snapshot.notificationSequence != notificationExecution
            ) {
                false
            } else {
                notificationLease = NotificationLease(token, notificationExecution)
                true
            }
        }
        if (!leased) {
            return
        }
        val requestGeneration = synchronized(stateLock) { stateSnapshot.speechGeneration }
        armProcessingTimeout(
            token,
            requestGeneration,
            notificationExecution,
            ProcessingKind.NOTIFICATION,
        )
        try {
            notificationProcessor.executeFenced(
                plan,
                markRead = { match ->
                    synchronized(stateLock) {
                        if (notificationRequestFence(token, notificationExecution)) {
                            store.markRead(match)
                        } else {
                            false
                        }
                    }
                },
                fence = { notificationRequestFence(token, notificationExecution) },
                onComplete = { result ->
                    completeNotification(token, notificationExecution, result)
                },
            )
        } catch (error: Exception) {
            completeNotification(token, notificationExecution, SpeechResult.ERROR)
            throw error
        }
    }

    /** Lock-free by contract: SpeechSequencer evaluates this while holding its consumer lock. */
    private fun notificationRequestFence(
        token: SessionToken,
        notificationExecution: Long,
    ): Boolean {
        val snapshot = stateSnapshot
        return snapshot.currentSession == token &&
            snapshot.notificationSequence == notificationExecution
    }

    private fun cancelNotificationProcessor(expectedExecution: Long) {
        notificationProcessor.cancelPending {
            stateSnapshot.notificationSequence == expectedExecution
        }
    }

    /** Runs after the processor's final mark-read callback, never after an intermediate chunk. */
    private fun completeNotification(
        token: SessionToken,
        notificationExecution: Long,
        result: SpeechResult,
    ) {
        val actions = PendingActions()
        val cause = if (result == SpeechResult.DONE) {
            VoiceTerminalCause.COMPLETED
        } else {
            VoiceTerminalCause.ERROR
        }
        var cleanupWon = false
        withStateTransition(actions) {
            val lease = notificationLease
            if (lease?.token != token || lease.execution != notificationExecution) {
                return@withStateTransition
            }
            if (result == SpeechResult.DONE || result == SpeechResult.ERROR) {
                cleanupWon = clearSessionLocked(
                    token = token,
                    generation = stateSnapshot.speechGeneration,
                    notificationExecution = notificationExecution,
                    actions = actions,
                    requireFreshPtt = false,
                    cause = cause,
                    cancelInput = result == SpeechResult.ERROR,
                )
            } else {
                notificationLease = null
            }
        }
        if (cleanupWon) {
            finishTerminalCleanup(token, actions, cleared = true, cause = cause)
        } else {
            clearNotificationLease(token, notificationExecution)
            actions.run()
        }
    }

    private fun clearNotificationLease(token: SessionToken, notificationExecution: Long) {
        synchronized(stateLock) {
            val lease = notificationLease
            if (lease?.token == token && lease.execution == notificationExecution) {
                notificationLease = null
            }
        }
    }

    private fun createOutputLeaseLocked(
        token: SessionToken,
        generation: Int,
        terminal: Boolean,
        actions: PendingActions,
        endSessionOnCompletion: Boolean = false,
        preserveBargeInInput: Boolean = false,
    ): OutputLease {
        // Starting real TTS ends the processing phase, even if its cancellation action loses a race.
        timeoutManager.cancelProcessingForTokenLocked(token, actions)
        // Notification chunks share one session-scoped recognizer. Other output retains the legacy
        // owner stop, and terminal feedback always invalidates current input before its TTS action.
        if (!preserveBargeInInput && (terminal || stateSnapshot.bargeInListening)) {
            stopInputLocked(actions)
        }
        stopOutputLocked(actions)
        publishLocked {
            it.copy(
                speechGeneration = generation,
                speaking = true,
                bargeInListening = if (preserveBargeInInput) {
                    it.bargeInListening
                } else {
                    false
                },
                bargeInTriggered = if (preserveBargeInInput) it.bargeInTriggered else false,
                terminalCause = null,
            )
        }
        val snapshot = stateSnapshot
        val lease = OutputLease(
            owner = Any(),
            token = token,
            generation = generation,
            execution = snapshot.notificationSequence,
            terminal = terminal,
            endSessionOnCompletion = endSessionOnCompletion,
            preserveBargeInInput = preserveBargeInInput,
            snapshotVersion = snapshot.version,
        )
        activeOutputLease = lease
        return lease
    }

    private fun dispatchTerminal(
        lease: OutputLease,
        text: String,
        call: TerminalCall,
    ) {
        try {
            dispatchOutput(lease, text, onStart = {}, onComplete = {}, terminalCall = call)
        } finally {
            call.finishCall()
        }
    }

    /** Raw owned output dispatch and all client callbacks run outside stateLock. */
    private fun dispatchOutput(
        lease: OutputLease,
        text: String,
        onStart: () -> Unit,
        onComplete: (SpeechResult) -> Unit,
        terminalCall: TerminalCall? = null,
        sanitize: Boolean = true,
    ) {
        val completed = AtomicBoolean(false)
        val complete: (SpeechResult) -> Unit = { result ->
            if (completed.compareAndSet(false, true)) {
                val accepted = onSpeechFinish(lease, result)
                val delivered = if (accepted) result else SpeechResult.STOPPED
                if (terminalCall != null) {
                    terminalCall.onResult(delivered, accepted)
                } else {
                    onComplete(delivered)
                }
            }
        }
        val start = {
            if (outputFence(lease)) {
                val accepted = onSpeechStart(lease, startBargeIn = !lease.terminal)
                if (accepted) {
                    onStart()
                }
            }
        }
        armOutputStartTimeout(lease, complete)
        try {
            if (sanitize) {
                speechOutput.speakOwned(
                    owner = lease.owner,
                    fence = { outputFence(lease) },
                    text = text,
                    onStart = start,
                    onComplete = complete,
                )
            } else {
                speechOutput.speakSanitizedOwned(
                    owner = lease.owner,
                    fence = { outputFence(lease) },
                    text = text,
                    onStart = start,
                    onComplete = complete,
                )
            }
        } catch (_: Exception) {
            complete(SpeechResult.ERROR)
        }
    }

    /** Arms the engine-pending/onStart budget independently for every real output lease. */
    private fun armOutputStartTimeout(
        lease: OutputLease,
        completion: (SpeechResult) -> Unit,
    ) {
        if (!timeoutManager.isEnabled) {
            return
        }
        val actions = PendingActions()
        withStateTransition(actions) {
            if (!outputFence(lease)) {
                return@withStateTransition
            }
            timeoutManager.armOutputLocked(
                owner = lease.owner,
                token = lease.token,
                generation = lease.generation,
                execution = lease.execution,
                kind = TimeoutKind.TTS_START,
                completion = completion,
                actions = actions,
                onFire = { onOutputTimeout(it, lease) },
            )
        }
        actions.run()
    }

    private fun onOutputTimeout(
        registration: TimeoutRegistration,
        lease: OutputLease,
    ) {
        val actions = PendingActions()
        var cleanupWon = false
        withStateTransition(actions) {
            if (!timeoutManager.isActive(registration)) {
                return@withStateTransition
            }
            if (!outputFence(lease)) {
                timeoutManager.cancelLocked(registration, actions)
                return@withStateTransition
            }
            // Revalidate owner, request, generation, execution and the exact output lease while
            // holding the same lock used by final DONE and replacement transitions.
            timeoutManager.cancelOutputLocked(lease.owner, actions)
            cleanupWon = clearSessionLocked(
                token = lease.token,
                generation = lease.generation,
                notificationExecution = lease.execution,
                actions = actions,
                requireFreshPtt = false,
                cause = VoiceTerminalCause.TIMEOUT,
                cancelInput = true,
            )
        }
        if (cleanupWon) {
            finishTerminalCleanup(
                lease.token,
                actions,
                cleared = true,
                cause = VoiceTerminalCause.TIMEOUT,
            )
            // Deliver one terminal result to checked-speech clients. The already-cleared fence
            // maps it to STOPPED and prevents a second cleanup or notification mark-read.
            registration.completion?.invoke(SpeechResult.ERROR)
        } else {
            actions.run()
        }
    }

    private fun clearTerminalSession(
        lease: OutputLease,
        cause: VoiceTerminalCause = VoiceTerminalCause.COMPLETED,
    ) {
        clearTerminalSession(lease.token, lease.generation, lease.execution, cause = cause)
    }

    private fun clearTerminalSession(
        token: SessionToken,
        generation: Int,
        notificationExecution: Long,
        requireFreshPtt: Boolean = true,
        cause: VoiceTerminalCause = VoiceTerminalCause.COMPLETED,
        cancelInput: Boolean = false,
    ) {
        val actions = PendingActions()
        val cleared = withStateTransition(actions) {
            clearSessionLocked(
                token = token,
                generation = generation,
                notificationExecution = notificationExecution,
                actions = actions,
                requireFreshPtt = requireFreshPtt,
                cause = cause,
                cancelInput = cancelInput,
            )
        }
        finishTerminalCleanup(token, actions, cleared, cause)
    }

    /** The single owner-scoped transition which retires a turn and releases its leases. */
    private fun clearSessionLocked(
        token: SessionToken,
        generation: Int,
        notificationExecution: Long,
        actions: PendingActions,
        requireFreshPtt: Boolean,
        cause: VoiceTerminalCause = VoiceTerminalCause.COMPLETED,
        cancelInput: Boolean = false,
    ): Boolean {
        val snapshot = stateSnapshot
        if (snapshot.currentSession != token ||
            snapshot.speechGeneration != generation ||
            snapshot.notificationSequence != notificationExecution ||
            (requireFreshPtt && !snapshot.awaitingFreshPtt)
        ) {
            return false
        }
        timeoutManager.cancelAllLocked(actions)
        val clearedGeneration = generation + 1
        val clearedExecution = notificationExecution + 1L
        conversationHistory.clear(token)
        publishLocked {
            it.copy(
                currentSession = null,
                speechGeneration = clearedGeneration,
                notificationSequence = clearedExecution,
                listening = false,
                speaking = false,
                bargeInListening = false,
                bargeInTriggered = false,
                bargeInSuppressed = false,
                terminalCause = cause,
            )
        }
        notificationLease = null
        actions.add { cancelNotificationProcessor(clearedExecution) }
        if (cancelInput) {
            cancelInputLocked(actions)
        } else {
            stopInputLocked(actions)
        }
        stopOutputLocked(actions)
        return true
    }

    private fun finishTerminalCleanup(
        token: SessionToken,
        actions: PendingActions,
        cleared: Boolean,
        cause: VoiceTerminalCause = VoiceTerminalCause.COMPLETED,
    ) {
        if (!cleared) {
            return
        }
        try {
            actions.run()
        } finally {
            // The winning clear is the only emission point; stale callbacks fail the fences above.
            terminalSessionListener(token, cause)
        }
    }

    private fun armProcessingTimeout(
        token: SessionToken,
        requestGeneration: Int,
        notificationExecution: Long,
        kind: ProcessingKind,
        requestScope: AssistantRequestScope? = null,
    ): Boolean {
        if (!timeoutManager.isEnabled) {
            return true
        }
        var armed = false
        val actions = PendingActions()
        withStateTransition(actions) {
            if (!isCurrentRequest(token, requestGeneration, notificationExecution) ||
                stateSnapshot.speaking ||
                activeOutputLease != null
            ) {
                return@withStateTransition
            }
            timeoutManager.armProcessingLocked(
                token = token,
                generation = requestGeneration,
                execution = notificationExecution,
                kind = kind,
                onCancel = requestScope?.let { scope -> { scope.cancel() } },
                actions = actions,
                onFire = { onProcessingTimeout(it) },
            )
            armed = true
        }
        actions.run()
        return armed
    }

    private fun onProcessingTimeout(registration: TimeoutRegistration) {
        val token = registration.token as? SessionToken
        val kind = registration.processingKind
        val actions = PendingActions()
        withStateTransition(actions) {
            if (kind == null || token == null || !timeoutManager.isActive(registration)) {
                return@withStateTransition
            }
            if (!isCurrentRequest(
                    token,
                    registration.generation,
                    registration.execution,
                ) ||
                stateSnapshot.speaking ||
                activeOutputLease != null
            ) {
                // In particular, a late processing fire cannot kill a valid TTS lease.
                timeoutManager.cancelLocked(registration, actions)
                return@withStateTransition
            }
            timeoutManager.cancelProcessingForTokenLocked(token, actions)
            val snapshot = stateSnapshot
            val nextGeneration = snapshot.speechGeneration + 1
            val nextExecution = snapshot.notificationSequence + 1L
            // Invalidate the complete old request and its private context before fallback speech.
            // The session token is retained only for fallback/follow-up with an empty history.
            conversationHistory.clear(token)
            publishLocked {
                it.copy(
                    speechGeneration = nextGeneration,
                    notificationSequence = nextExecution,
                    listening = false,
                    speaking = false,
                    bargeInListening = false,
                    bargeInTriggered = false,
                    bargeInSuppressed = false,
                    terminalCause = null,
                )
            }
            notificationLease = null
            actions.add { cancelNotificationProcessor(nextExecution) }
            cancelInputLocked(actions)
            stopOutputLocked(actions)
            val fallback = when (kind) {
                ProcessingKind.CHAT -> "Il servizio Mistral non è raggiungibile."
                ProcessingKind.SEARCH -> "Il servizio di ricerca Mistral non è raggiungibile."
                ProcessingKind.NOTIFICATION -> "Non ho capito. Riprova."
            }
            actions.add {
                speak(
                    fallback,
                    token,
                    nextGeneration,
                    nextExecution,
                )
            }
        }
        actions.run()
    }

    private fun interpretSearch(
        query: String,
        token: SessionToken,
        requestGeneration: Int,
        notificationExecution: Long,
    ) {
        searchExecutor.execute {
            if (!isCurrentSearchRequest(token, requestGeneration, notificationExecution)) {
                return@execute
            }
            val requestScope = if (!timeoutManager.isEnabled) {
                null
            } else {
                gatewayProvider.newRequestScope()
            }
            val armed = armProcessingTimeout(
                token,
                requestGeneration,
                notificationExecution,
                ProcessingKind.SEARCH,
                requestScope,
            )
            if (!armed) {
                requestScope?.cancel()
                return@execute
            }
            val request = SearchRequest(
                query = query.trim(),
                history = conversationHistory.snapshot(token, ConversationMode.SEARCH),
            )
            try {
                if (!isCurrentSearchRequest(token, requestGeneration, notificationExecution)) {
                    return@execute
                }
                val answer = runWithRequestScope(requestScope) {
                    gatewayProvider.search(request)
                }
                val sanitized = SpeechTextSanitizer.sanitize(answer)
                if (!isCurrentSearchRequest(token, requestGeneration, notificationExecution)) {
                    return@execute
                }
                if (sanitized.isEmpty()) {
                    dispatchSearchText(
                        "L'agent di ricerca non ha restituito una risposta leggibile.",
                        token,
                        requestGeneration,
                        notificationExecution,
                        exchange = null,
                    )
                } else {
                    dispatchSearchText(
                        sanitized,
                        token,
                        requestGeneration,
                        notificationExecution,
                        SearchExchange(request.query, answer.trim()),
                    )
                }
            } catch (error: AssistantException) {
                if (!isCurrentSearchRequest(token, requestGeneration, notificationExecution)) {
                    return@execute
                }
                val fallback = "Il servizio di ricerca Mistral non è raggiungibile."
                val message = SpeechTextSanitizer.sanitize(error.userMessage ?: fallback)
                    .ifEmpty { fallback }
                dispatchSearchText(
                    message,
                    token,
                    requestGeneration,
                    notificationExecution,
                    exchange = null,
                )
            }
        }
    }

    private fun <T> runWithRequestScope(
        requestScope: AssistantRequestScope?,
        block: () -> T,
    ): T = if (requestScope == null) {
        block()
    } else {
        requestScope.run(block)
    }

    private fun isCurrentSearchRequest(
        token: SessionToken,
        requestGeneration: Int,
        notificationExecution: Long,
    ): Boolean {
        val snapshot = stateSnapshot
        return snapshot.currentSession == token &&
            snapshot.speechGeneration == requestGeneration &&
            snapshot.notificationSequence == notificationExecution &&
            !snapshot.awaitingFreshPtt
    }

    /** Agent output is already sanitized and always bypasses directive parsing and handling. */
    private fun dispatchSearchText(
        text: String,
        token: SessionToken,
        requestGeneration: Int,
        notificationExecution: Long,
        exchange: SearchExchange?,
    ) {
        callbackExecutor.execute {
            val actions = PendingActions()
            try {
                batchActions(actions) {
                    synchronized(stateLock) {
                        if (!isCurrentSearchRequest(
                                token,
                                requestGeneration,
                                notificationExecution,
                            )
                        ) {
                            return@synchronized
                        }
                        if (exchange != null) {
                            conversationHistory.append(
                                token,
                                ConversationMode.SEARCH,
                                ConversationTurn(ConversationRole.USER, exchange.query),
                                ConversationTurn(ConversationRole.ASSISTANT, exchange.answer),
                            )
                        }
                        speakWithBargeInLocked(
                            text = text,
                            token = token,
                            onStart = {},
                            onComplete = {},
                            actions = actions,
                            sanitize = false,
                            endSessionOnCompletion = true,
                        )
                    }
                }
            } finally {
                actions.run()
            }
        }
    }

    private fun interpret(
        command: String,
        token: SessionToken,
        requestGeneration: Int,
        notificationExecution: Long,
        speakOnly: Boolean = false,
    ) {
        ioExecutor.execute {
            if (!isCurrentRequest(token, requestGeneration, notificationExecution)) {
                return@execute
            }
            val requestScope = if (!timeoutManager.isEnabled) {
                null
            } else {
                gatewayProvider.newRequestScope()
            }
            val armed = armProcessingTimeout(
                token,
                requestGeneration,
                notificationExecution,
                ProcessingKind.CHAT,
                requestScope,
            )
            if (!armed) {
                requestScope?.cancel()
                return@execute
            }
            try {
                if (!isCurrentRequest(token, requestGeneration, notificationExecution)) {
                    return@execute
                }
                val directive = runWithRequestScope(requestScope) {
                    gatewayProvider.get().interpret(command, AssistantContext())
                }
                if (!isCurrentRequest(token, requestGeneration, notificationExecution)) {
                    return@execute
                }
                dispatch(directive, token, requestGeneration, notificationExecution, speakOnly)
            } catch (error: AssistantException) {
                if (isCurrentRequest(token, requestGeneration, notificationExecution)) {
                    speak(
                        error.userMessage ?: "Il servizio Mistral non è raggiungibile.",
                        token,
                        requestGeneration,
                        notificationExecution,
                    )
                }
            }
        }
    }

    private fun isCurrentRequest(
        token: SessionToken,
        requestGeneration: Int,
        notificationExecution: Long,
    ): Boolean {
        val snapshot = stateSnapshot
        return snapshot.currentSession == token &&
            snapshot.speechGeneration == requestGeneration &&
            snapshot.notificationSequence == notificationExecution &&
            !snapshot.awaitingFreshPtt
    }

    private fun dispatch(
        directive: AssistantDirective,
        token: SessionToken,
        requestGeneration: Int,
        notificationExecution: Long,
        speakOnly: Boolean,
    ) {
        callbackExecutor.execute {
            val actions = PendingActions()
            try {
                batchActions(actions) {
                    synchronized(stateLock) {
                        if (!isCurrentRequest(token, requestGeneration, notificationExecution)) {
                            return@synchronized
                        }
                        // Preserve atomic directive validation. sessionSpeechOutput batches its raw
                        // owned dispatch into [actions], which runs after this lock is released.
                        if (speakOnly && directive !is AssistantDirective.Speak) {
                            sessionSpeechOutput.speak("Per Phone o Signal, premi PTT.")
                        } else {
                            val completion = directiveHandler.handleWithCompletion(directive)
                            if (completion is DirectiveCompletion.ConfirmationPosted) {
                                sessionSpeechOutput.speak(completion.feedback)
                            }
                        }
                    }
                }
            } finally {
                actions.run()
            }
        }
    }

    private fun speak(
        text: String,
        token: SessionToken,
        requestGeneration: Int,
        notificationExecution: Long,
    ) {
        callbackExecutor.execute {
            val actions = PendingActions()
            try {
                batchActions(actions) {
                    synchronized(stateLock) {
                        if (!isCurrentRequest(token, requestGeneration, notificationExecution)) {
                            return@synchronized
                        }
                        sessionSpeechOutput.speak(text)
                    }
                }
            } finally {
                actions.run()
            }
        }
    }

    private fun speakWithBargeInLocked(
        text: String,
        token: SessionToken,
        onStart: () -> Unit,
        onComplete: (SpeechResult) -> Unit,
        actions: PendingActions,
        sanitize: Boolean = true,
        endSessionOnCompletion: Boolean = false,
        preserveBargeInInput: Boolean = false,
    ): SpeechResult? {
        val snapshot = stateSnapshot
        if (snapshot.currentSession != token || snapshot.awaitingFreshPtt) {
            return SpeechResult.STOPPED
        }
        val sanitized = if (sanitize) SpeechTextSanitizer.sanitize(text) else text
        if (sanitized.isEmpty()) {
            if (endSessionOnCompletion) {
                actions.add {
                    clearTerminalSession(
                        token = token,
                        generation = snapshot.speechGeneration,
                        notificationExecution = snapshot.notificationSequence,
                        requireFreshPtt = false,
                    )
                }
            }
            return SpeechResult.DONE
        }
        val lease = createOutputLeaseLocked(
            token = token,
            generation = snapshot.speechGeneration + 1,
            terminal = false,
            actions = actions,
            endSessionOnCompletion = endSessionOnCompletion,
            preserveBargeInInput = preserveBargeInInput,
        )
        actions.add { dispatchOutput(lease, sanitized, onStart, onComplete, sanitize = sanitize) }
        return null
    }

    /** Starts barge-in outside stateLock through [PendingActions], and reports lease validity. */
    private fun onSpeechStart(lease: OutputLease, startBargeIn: Boolean): Boolean {
        val actions = PendingActions()
        val accepted = withStateTransition(actions) {
            if (!outputFence(lease)) {
                false
            } else {
                timeoutManager.outputStartedLocked(
                    owner = lease.owner,
                    token = lease.token,
                    generation = lease.generation,
                    execution = lease.execution,
                    actions = actions,
                    onFire = { onOutputTimeout(it, lease) },
                )
                if (startBargeIn && !stateSnapshot.listening && !stateSnapshot.awaitingFreshPtt) {
                    startBargeInLocked(lease, actions)
                }
                true
            }
        }
        actions.run()
        return accepted
    }

    /** Retires this output lease, or atomically retires the whole turn for natural terminal TTS. */
    private fun onSpeechFinish(
        lease: OutputLease,
        result: SpeechResult,
    ): Boolean {
        val actions = PendingActions()
        val cause = result.terminalCause()
        var cleanupWon = false
        val accepted = withStateTransition(actions) {
            // A final result wins only while its exact lease and timeout registration are current.
            timeoutManager.cancelOutputLocked(lease.owner, actions)
            if (!outputFence(lease)) {
                false
            } else if (lease.endSessionOnCompletion) {
                cleanupWon = clearSessionLocked(
                    token = lease.token,
                    generation = lease.generation,
                    notificationExecution = lease.execution,
                    actions = actions,
                    requireFreshPtt = false,
                    cause = cause,
                    cancelInput = result == SpeechResult.ERROR,
                )
                cleanupWon
            } else {
                retireOutputLocked(lease, actions)
                val preserveBargeIn = stateSnapshot.bargeInListening &&
                    (stateSnapshot.bargeInTriggered ||
                        (lease.preserveBargeInInput && !stateSnapshot.bargeInSuppressed))
                if (!preserveBargeIn && stateSnapshot.bargeInListening) {
                    stopInputLocked(actions)
                }
                publishLocked(advanceVersion = !preserveBargeIn) {
                    it.copy(
                        speaking = false,
                        bargeInListening = if (preserveBargeIn) {
                            it.bargeInListening
                        } else {
                            false
                        },
                        bargeInTriggered = if (preserveBargeIn) it.bargeInTriggered else false,
                    )
                }
                true
            }
        }
        if (cleanupWon) {
            finishTerminalCleanup(lease.token, actions, cleared = true, cause = cause)
        } else {
            actions.run()
        }
        return accepted
    }

    private fun startBargeInLocked(lease: OutputLease, actions: PendingActions) {
        if (!outputFence(lease) || stateSnapshot.bargeInListening ||
            stateSnapshot.bargeInSuppressed
        ) {
            return
        }
        // The recognizer belongs to the session execution and can survive output-chunk changes.
        publishLocked(advanceVersion = false) {
            it.copy(bargeInListening = true, bargeInTriggered = false)
        }
        scheduleInputLocked(lease.token, InputPurpose.BARGE_IN, actions)
    }

    private fun onBargeInPartial(lease: InputLease, transcript: String) {
        val actions = PendingActions()
        withStateTransition(actions) {
            if (lease.purpose != InputPurpose.BARGE_IN ||
                !inputFence(lease) ||
                !WakeWordDetector.containsWakeWord(transcript)
            ) {
                return@withStateTransition
            }
            stopTalkingLocked(lease, actions)
        }
        actions.run()
    }

    private fun onBargeInTranscript(lease: InputLease, transcript: String) {
        val actions = PendingActions()
        withStateTransition(actions) {
            if (lease.purpose != InputPurpose.BARGE_IN || !inputFence(lease)) {
                return@withStateTransition
            }
            val snapshot = stateSnapshot
            val shouldHandle = transcript.isNotBlank() &&
                (snapshot.bargeInTriggered || WakeWordDetector.containsWakeWord(transcript))
            retireInputLocked(lease, actions)
            if (shouldHandle) {
                stopOutputLocked(actions)
                publishLocked {
                    it.copy(
                        speaking = false,
                        bargeInListening = false,
                        bargeInTriggered = false,
                    )
                }
                handleTranscriptLocked(
                    transcript,
                    lease.token,
                    actions,
                    automaticFollowUp = true,
                )
            } else {
                // Non-command and empty finals retire only this recognizer; never restart it.
                val cleanupIdleSession = snapshot.bargeInTriggered && !snapshot.speaking
                publishLocked(advanceVersion = false) {
                    it.copy(
                        bargeInListening = false,
                        bargeInTriggered = false,
                        bargeInSuppressed = true,
                    )
                }
                if (cleanupIdleSession) {
                    actions.add {
                        clearTerminalSession(
                            token = lease.token,
                            generation = snapshot.speechGeneration,
                            notificationExecution = snapshot.notificationSequence,
                            requireFreshPtt = false,
                        )
                    }
                }
            }
        }
        actions.run()
    }

    private fun onBargeInError(lease: InputLease) {
        val actions = PendingActions()
        withStateTransition(actions) {
            if (lease.purpose != InputPurpose.BARGE_IN || !inputFence(lease)) {
                return@withStateTransition
            }
            val snapshot = stateSnapshot
            val cleanupIdleSession = snapshot.bargeInTriggered && !snapshot.speaking
            cancelInputLocked(actions)
            // Recognition failure must not convert the still-active TTS result to STOPPED or
            // permit a later chunk to acquire a fresh recognizer in this same session.
            publishLocked(advanceVersion = false) {
                it.copy(
                    bargeInListening = false,
                    bargeInTriggered = false,
                    bargeInSuppressed = true,
                )
            }
            if (cleanupIdleSession) {
                actions.add {
                    clearTerminalSession(
                        token = lease.token,
                        generation = snapshot.speechGeneration,
                        notificationExecution = snapshot.notificationSequence,
                        requireFreshPtt = false,
                        cause = VoiceTerminalCause.ERROR,
                        cancelInput = true,
                    )
                }
            }
        }
        actions.run()
    }

    private fun stopTalkingLocked(lease: InputLease, actions: PendingActions) {
        val snapshot = stateSnapshot
        if (snapshot.currentSession != lease.token ||
            snapshot.notificationSequence != lease.execution ||
            snapshot.bargeInTriggered
        ) {
            return
        }
        stopOutputLocked(actions)
        // Keep the barge-in input lease valid for its final transcript. Output is fenced by both
        // owner removal and speaking=false, so its completion cannot mark a notification read.
        publishLocked(advanceVersion = false) {
            it.copy(speaking = false, bargeInTriggered = true)
        }
        // Once TTS is stopped there is no output watchdog left. Bound the triggered command with
        // the same absolute utterance budget; repeated wake-word partials never rearm it.
        timeoutManager.armCommandLocked(
            owner = lease.owner,
            token = lease.token,
            generation = snapshot.speechGeneration,
            execution = lease.execution,
            kind = TimeoutKind.COMMAND_UTTERANCE,
            actions = actions,
            onFire = { onBargeInInputTimeout(it, lease) },
        )
    }

    private fun onBargeInInputTimeout(
        registration: TimeoutRegistration,
        lease: InputLease,
    ) {
        val actions = PendingActions()
        var cleanupWon = false
        withStateTransition(actions) {
            if (!timeoutManager.isActive(registration)) {
                return@withStateTransition
            }
            if (lease.purpose != InputPurpose.BARGE_IN || !inputFence(lease)) {
                timeoutManager.cancelLocked(registration, actions)
                return@withStateTransition
            }
            cleanupWon = clearSessionLocked(
                token = lease.token,
                generation = stateSnapshot.speechGeneration,
                notificationExecution = lease.execution,
                actions = actions,
                requireFreshPtt = false,
                cause = VoiceTerminalCause.TIMEOUT,
                cancelInput = true,
            )
        }
        if (cleanupWon) {
            finishTerminalCleanup(
                lease.token,
                actions,
                cleared = true,
                cause = VoiceTerminalCause.TIMEOUT,
            )
        } else {
            actions.run()
        }
    }
}
