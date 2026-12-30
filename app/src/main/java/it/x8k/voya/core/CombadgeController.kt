package it.x8k.voya.core

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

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
    private val terminalSessionListener: (SessionToken) -> Unit = {},
) {
    class SessionToken internal constructor(internal val id: Long) {
        override fun equals(other: Any?): Boolean =
            this === other || (other is SessionToken && id == other.id)

        override fun hashCode(): Int = id.hashCode()
    }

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
        val awaitingFreshPtt: Boolean = false,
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
        val snapshotVersion: Long,
    )

    private val stateLock = Any()
    private val sessionSequence = AtomicLong(0L)
    private val notificationExecuteLock = ReentrantLock()
    private var notificationLease: NotificationLease? = null

    @Volatile
    private var stateSnapshot = StateSnapshot()

    @Volatile
    private var activeInputLease: InputLease? = null

    @Volatile
    private var activeOutputLease: OutputLease? = null

    /** Side effects which must not run while stateLock is held. */
    private inner class PendingActions {
        private val actions = mutableListOf<() -> Unit>()

        fun add(action: () -> Unit) {
            actions.add(action)
        }

        fun run() {
            val batch = actionBatch.get()
            if (batch != null && batch !== this) {
                batch.actions.addAll(actions)
                return
            }
            var index = 0
            while (index < actions.size) {
                actions[index]()
                index += 1
            }
        }
    }

    /* Defers raw work when legacy directive code validates and runs synchronously under lock. */
    private val actionBatch = ThreadLocal<PendingActions?>()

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
    ): T = synchronized(stateLock) {
        block()
    }

    /**
     * Publishes an immutable snapshot atomically. The version is a dispatch epoch: barge-in-only
     * recognizer changes retain it so they do not revoke the TTS lease which owns the recognizer.
     * Owner identity still retires each replaced recognizer. All other lease-invalidating
     * transitions advance it.
     */
    private fun publishLocked(
        advanceVersion: Boolean = true,
        update: (StateSnapshot) -> StateSnapshot,
    ) {
        val current = stateSnapshot
        val updated = update(current)
        if (updated == current) {
            return
        }
        stateSnapshot = updated.copy(
            version = if (advanceVersion) current.version + 1L else current.version,
        )
    }

    /* Lock-free platform fences: volatile snapshot/owner reads only, never stateLock or calls. */
    private fun inputFence(lease: InputLease): Boolean {
        val ownerBefore = activeInputLease?.owner
        val snapshotBefore = stateSnapshot
        val ownerAfter = activeInputLease?.owner
        val snapshotAfter = stateSnapshot
        return ownerBefore === lease.owner &&
            ownerAfter === lease.owner &&
            snapshotBefore.version == snapshotAfter.version &&
            inputLeaseMatches(snapshotAfter, lease)
    }

    private fun inputLeaseMatches(snapshot: StateSnapshot, lease: InputLease): Boolean =
        snapshot.version == lease.snapshotVersion &&
            snapshot.currentSession == lease.token &&
            snapshot.speechGeneration == lease.generation &&
            snapshot.notificationSequence == lease.execution &&
            !snapshot.awaitingFreshPtt &&
            when (lease.purpose) {
                InputPurpose.COMMAND -> snapshot.listening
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
        actions.add { speechInput.stopOwned(lease.owner) }
        return lease
    }

    private fun retireInputLocked(lease: InputLease): Boolean {
        val active = activeInputLease ?: return false
        if (active.owner !== lease.owner) {
            return false
        }
        activeInputLease = null
        return true
    }

    /** Captures and clears exactly the active output lease; owner mismatch is a platform no-op. */
    private fun stopOutputLocked(actions: PendingActions): OutputLease? {
        val lease = activeOutputLease ?: return null
        activeOutputLease = null
        actions.add { speechOutput.stopOwned(lease.owner) }
        return lease
    }

    private fun retireOutputLocked(lease: OutputLease): Boolean {
        val active = activeOutputLease ?: return false
        if (active.owner !== lease.owner) {
            return false
        }
        activeOutputLease = null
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
        actions.add { dispatchInput(lease) }
        return lease
    }

    private fun dispatchInput(lease: InputLease) {
        when (lease.purpose) {
            InputPurpose.COMMAND -> speechInput.startOwned(
                owner = lease.owner,
                fence = { inputFence(lease) },
                onTranscript = { transcript -> completeCommand(lease, transcript) },
                onError = { failCommand(lease) },
            )
            InputPurpose.BARGE_IN -> {
                try {
                    speechInput.startOwned(
                        owner = lease.owner,
                        fence = { inputFence(lease) },
                        onTranscript = { transcript -> onBargeInTranscript(lease, transcript) },
                        onPartialTranscript = { transcript -> onBargeInPartial(lease, transcript) },
                        onError = { onBargeInError(lease) },
                    )
                } catch (_: Exception) {
                    onBargeInError(lease)
                }
            }
        }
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
                clearTerminalSession(lease)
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
                clearTerminalSession(lease)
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
            val immediateResult = synchronized(stateLock) {
                val token = stateSnapshot.currentSession ?: return@synchronized SpeechResult.STOPPED
                if (stateSnapshot.awaitingFreshPtt) {
                    return@synchronized SpeechResult.STOPPED
                }
                speakWithBargeInLocked(text, token, onStart, onComplete, actions)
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
            val immediateResult = synchronized(stateLock) {
                val lease = notificationLease ?: return@synchronized SpeechResult.STOPPED
                val snapshot = stateSnapshot
                if (snapshot.currentSession != lease.token ||
                    snapshot.notificationSequence != lease.execution ||
                    snapshot.awaitingFreshPtt
                ) {
                    return@synchronized SpeechResult.STOPPED
                }
                speakWithBargeInLocked(
                    text = text,
                    token = lease.token,
                    onStart = onStart,
                    onComplete = onComplete,
                    actions = actions,
                    sanitize = false,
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
        val actions = PendingActions()
        val token = withStateTransition(actions) {
            val snapshot = stateSnapshot
            if (snapshot.listening) {
                // A repeated press is a true no-op: in particular it cannot revoke the input fence.
                snapshot.currentSession
            } else {
                startSessionLocked(actions)
            }
        }
        actions.run()
        return token
    }

    private fun startSessionLocked(actions: PendingActions): SessionToken {
        stateSnapshot.currentSession?.let(conversationHistory::clear)
        val token = SessionToken(sessionSequence.incrementAndGet())
        publishLocked {
            it.copy(
                currentSession = token,
                listening = true,
                awaitingFreshPtt = false,
            )
        }
        resetSpeechLocked(actions)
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
            publishLocked { it.copy(listening = false) }
            val terminal = handleTranscriptLocked(transcript, lease.token, actions)
            if (!terminal) {
                retireInputLocked(lease)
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
            retireInputLocked(lease)
            publishLocked { it.copy(listening = false) }
            val requestGeneration = stateSnapshot.speechGeneration
            actions.add {
                speak("Non ho capito. Riprova.", lease.token, requestGeneration)
            }
            true
        }
        if (accepted) {
            actions.run()
        }
    }

    fun onTranscript(transcript: String): SessionToken? {
        val actions = PendingActions()
        val token = withStateTransition(actions) {
            val snapshot = stateSnapshot
            if (snapshot.awaitingFreshPtt) {
                // Rejected text must not advance the epoch or disturb terminal feedback.
                return@withStateTransition null
            }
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
            publishLocked { it.copy(currentSession = newToken) }
            handleTranscriptLocked(transcript, newToken, actions)
            newToken
        }
        actions.run()
        return token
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
                    speak("Dimmi il comando.", token, requestGeneration)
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
            speak("Per leggere le notifiche, premi PTT.", token, requestGeneration)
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
        actions.add {
            scheduleNotificationPlan(preparation, token, notificationExecution, inputLease)
        }
        return true
    }

    /** Formatting is isolated from gateway work and cooperatively cancelled when stale. */
    private fun scheduleNotificationPlan(
        preparation: NotificationPreparation,
        token: SessionToken,
        notificationExecution: Long,
        inputLease: InputLease?,
    ) {
        val fence = { isCurrentNotificationExecution(token, notificationExecution) }
        notificationExecutor.execute {
            if (!fence()) return@execute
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
                retireInputLocked(inputLease)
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
            if (stateSnapshot.currentSession != token) {
                return@withStateTransition false
            }
            stopInternalLocked(
                stopSharedOutput = stateSnapshot.speaking,
                actions = actions,
            )
            true
        }
        if (stopped) {
            actions.run()
        }
        return stopped
    }

    private fun stopInternalLocked(stopSharedOutput: Boolean, actions: PendingActions) {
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

    /** Serializes cancel, lease assignment, and execute without holding stateLock while waiting. */
    private fun executeNotificationPlan(
        plan: NotificationSpeechPlan,
        token: SessionToken,
        notificationExecution: Long,
    ) {
        notificationExecuteLock.lock()
        try {
            val stillCurrent = synchronized(stateLock) {
                stateSnapshot.currentSession == token &&
                    stateSnapshot.notificationSequence == notificationExecution
            }
            if (!stillCurrent) {
                return
            }
            notificationProcessor.cancelPending()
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
            try {
                notificationProcessor.execute(
                    plan,
                    markRead = { match ->
                        synchronized(stateLock) {
                            val snapshot = stateSnapshot
                            if (snapshot.currentSession == token &&
                                snapshot.notificationSequence == notificationExecution
                            ) {
                                store.markRead(match)
                            } else {
                                false
                            }
                        }
                    },
                    onComplete = { clearNotificationLease(token, notificationExecution) },
                )
            } catch (error: Exception) {
                clearNotificationLease(token, notificationExecution)
                throw error
            }
        } finally {
            notificationExecuteLock.unlock()
        }
    }

    private fun cancelNotificationProcessor(expectedExecution: Long) {
        notificationExecuteLock.lock()
        try {
            val current = synchronized(stateLock) {
                stateSnapshot.notificationSequence == expectedExecution
            }
            if (!current) {
                return
            }
            notificationProcessor.cancelPending()
        } finally {
            notificationExecuteLock.unlock()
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
    ): OutputLease {
        // Terminal feedback always invalidates and stops current input before its TTS action.
        // Ordinary TTS retains the legacy command-listening behavior and stops barge-in input.
        if (terminal || stateSnapshot.bargeInListening) {
            stopInputLocked(actions)
        }
        stopOutputLocked(actions)
        publishLocked {
            it.copy(
                speechGeneration = generation,
                speaking = true,
                bargeInListening = false,
                bargeInTriggered = false,
            )
        }
        val snapshot = stateSnapshot
        val lease = OutputLease(
            owner = Any(),
            token = token,
            generation = generation,
            execution = snapshot.notificationSequence,
            terminal = terminal,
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
                val accepted = onSpeechFinish(lease)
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
                val accepted = lease.terminal || onSpeechStart(lease)
                if (accepted) {
                    onStart()
                }
            }
        }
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

    private fun clearTerminalSession(lease: OutputLease) {
        clearTerminalSession(lease.token, lease.generation, lease.execution)
    }

    private fun clearTerminalSession(
        token: SessionToken,
        generation: Int,
        notificationExecution: Long,
    ) {
        val actions = PendingActions()
        val cleared = withStateTransition(actions) {
            val snapshot = stateSnapshot
            if (snapshot.currentSession != token ||
                snapshot.speechGeneration != generation ||
                snapshot.notificationSequence != notificationExecution ||
                !snapshot.awaitingFreshPtt
            ) {
                return@withStateTransition false
            }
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
                )
            }
            notificationLease = null
            actions.add { cancelNotificationProcessor(clearedExecution) }
            stopInputLocked(actions)
            stopOutputLocked(actions)
            true
        }
        if (!cleared) {
            return
        }
        try {
            actions.run()
        } finally {
            // The winning clear is the only emission point; stale callbacks fail the fences above.
            terminalSessionListener(token)
        }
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
            val request = SearchRequest(
                query = query.trim(),
                history = conversationHistory.snapshot(token, ConversationMode.SEARCH),
            )
            try {
                if (!isCurrentSearchRequest(token, requestGeneration, notificationExecution)) {
                    return@execute
                }
                val answer = gatewayProvider.search(request)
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
        speakOnly: Boolean = false,
    ) {
        ioExecutor.execute {
            if (!isCurrentRequest(token, requestGeneration)) {
                return@execute
            }
            try {
                val directive = gatewayProvider.get().interpret(command, AssistantContext())
                if (!isCurrentRequest(token, requestGeneration)) {
                    return@execute
                }
                dispatch(directive, token, requestGeneration, speakOnly)
            } catch (error: AssistantException) {
                if (isCurrentRequest(token, requestGeneration)) {
                    speak(
                        error.userMessage ?: "Il servizio Mistral non è raggiungibile.",
                        token,
                        requestGeneration,
                    )
                }
            }
        }
    }

    private fun isCurrentRequest(token: SessionToken, requestGeneration: Int): Boolean {
        val snapshot = stateSnapshot
        return snapshot.currentSession == token &&
            snapshot.speechGeneration == requestGeneration
    }

    private fun dispatch(
        directive: AssistantDirective,
        token: SessionToken,
        requestGeneration: Int,
        speakOnly: Boolean,
    ) {
        callbackExecutor.execute {
            val actions = PendingActions()
            try {
                batchActions(actions) {
                    synchronized(stateLock) {
                        if (!isCurrentRequest(token, requestGeneration)) {
                            return@synchronized
                        }
                        // Preserve atomic directive validation. sessionSpeechOutput batches its raw
                        // owned dispatch into [actions], which runs after this lock is released.
                        if (speakOnly && directive !is AssistantDirective.Speak) {
                            sessionSpeechOutput.speak("Per Phone o Signal, premi PTT.")
                        } else {
                            directiveHandler.handle(directive)
                        }
                    }
                }
            } finally {
                actions.run()
            }
        }
    }

    private fun speak(text: String, token: SessionToken, requestGeneration: Int) {
        callbackExecutor.execute {
            val actions = PendingActions()
            try {
                batchActions(actions) {
                    synchronized(stateLock) {
                        if (!isCurrentRequest(token, requestGeneration)) {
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
    ): SpeechResult? {
        val snapshot = stateSnapshot
        if (snapshot.currentSession != token || snapshot.awaitingFreshPtt) {
            return SpeechResult.STOPPED
        }
        val sanitized = if (sanitize) SpeechTextSanitizer.sanitize(text) else text
        if (sanitized.isEmpty()) {
            return SpeechResult.DONE
        }
        val lease = createOutputLeaseLocked(
            token = token,
            generation = snapshot.speechGeneration + 1,
            terminal = false,
            actions = actions,
        )
        actions.add { dispatchOutput(lease, sanitized, onStart, onComplete, sanitize = sanitize) }
        return null
    }

    /** Starts barge-in outside stateLock through [PendingActions], and reports lease validity. */
    private fun onSpeechStart(lease: OutputLease): Boolean {
        val actions = PendingActions()
        val accepted = synchronized(stateLock) {
            if (!outputFence(lease)) {
                false
            } else {
                if (!stateSnapshot.listening && !stateSnapshot.awaitingFreshPtt) {
                    startBargeInLocked(lease, actions)
                }
                true
            }
        }
        actions.run()
        return accepted
    }

    /** Retires only this output lease and stops its barge-in recognizer when appropriate. */
    private fun onSpeechFinish(lease: OutputLease): Boolean {
        val actions = PendingActions()
        val accepted = synchronized(stateLock) {
            if (!outputFence(lease)) {
                false
            } else {
                retireOutputLocked(lease)
                val preserveBargeIn = stateSnapshot.bargeInTriggered &&
                    stateSnapshot.bargeInListening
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
                    )
                }
                true
            }
        }
        actions.run()
        return accepted
    }

    private fun startBargeIn(lease: OutputLease) {
        val actions = PendingActions()
        synchronized(stateLock) {
            if (outputFence(lease)) {
                startBargeInLocked(lease, actions)
            }
        }
        actions.run()
    }

    private fun startBargeInLocked(lease: OutputLease, actions: PendingActions) {
        if (!outputFence(lease) || stateSnapshot.bargeInListening) {
            return
        }
        // This recognizer belongs to the still-valid output lease. Do not advance its epoch.
        publishLocked(advanceVersion = false) {
            it.copy(bargeInListening = true, bargeInTriggered = false)
        }
        scheduleInputLocked(lease.token, InputPurpose.BARGE_IN, actions)
    }

    private fun onBargeInPartial(lease: InputLease, transcript: String) {
        val actions = PendingActions()
        synchronized(stateLock) {
            if (lease.purpose != InputPurpose.BARGE_IN ||
                !inputFence(lease) ||
                !WakeWordDetector.containsWakeWord(transcript)
            ) {
                return@synchronized
            }
            stopTalkingLocked(lease, actions)
        }
        actions.run()
    }

    private fun onBargeInTranscript(lease: InputLease, transcript: String) {
        val actions = PendingActions()
        synchronized(stateLock) {
            if (lease.purpose != InputPurpose.BARGE_IN || !inputFence(lease)) {
                return@synchronized
            }
            val snapshot = stateSnapshot
            val shouldHandle = snapshot.bargeInTriggered ||
                WakeWordDetector.containsWakeWord(transcript)
            retireInputLocked(lease)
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
                // A non-command final result only replaces the recognizer, not the TTS epoch.
                publishLocked(advanceVersion = false) {
                    it.copy(bargeInListening = false, bargeInTriggered = false)
                }
                val output = activeOutputLease
                if (snapshot.speaking && output != null &&
                    output.token == lease.token && output.generation == lease.generation &&
                    outputFence(output)
                ) {
                    actions.add { startBargeIn(output) }
                }
            }
        }
        actions.run()
    }

    private fun onBargeInError(lease: InputLease) {
        synchronized(stateLock) {
            if (lease.purpose != InputPurpose.BARGE_IN || !inputFence(lease)) {
                return@synchronized
            }
            retireInputLocked(lease)
            // Recognition failure must not convert the still-active TTS result to STOPPED.
            publishLocked(advanceVersion = false) {
                it.copy(bargeInListening = false, bargeInTriggered = false)
            }
        }
    }

    private fun stopTalkingLocked(lease: InputLease, actions: PendingActions) {
        val snapshot = stateSnapshot
        if (snapshot.currentSession != lease.token ||
            snapshot.speechGeneration != lease.generation
        ) {
            return
        }
        stopOutputLocked(actions)
        // Keep the barge-in input lease valid for its final transcript. Output is fenced by both
        // owner removal and speaking=false, so its completion cannot mark a notification read.
        publishLocked(advanceVersion = false) {
            it.copy(speaking = false, bargeInTriggered = true)
        }
    }
}
