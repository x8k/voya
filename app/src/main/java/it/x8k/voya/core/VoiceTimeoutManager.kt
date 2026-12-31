package it.x8k.voya.core

/**
 * Owns delayed voice-work registrations and their scheduler lifecycle.
 *
 * The controller supplies the state lock and the fire callback for each registration. Registrations
 * carry opaque identity keys rather than controller lease types: the controller remains responsible
 * for lease/fence decisions and for the state transition performed when a timer fires.
 */
internal class VoiceTimeoutManager(
    private val scheduler: VoiceSessionScheduler?,
    private val stateLock: Any,
    private val timeoutPolicy: VoiceTimeoutPolicy,
) {
    internal enum class TimeoutKind {
        COMMAND_INITIAL,
        COMMAND_UTTERANCE,
        COMMAND_FINAL_RESULT,
        PROCESSING,
        TTS_START,
        TTS_COMPLETION,
    }

    internal enum class ProcessingKind {
        CHAT,
        SEARCH,
        NOTIFICATION,
    }

    /** Clean port for the controller's deferred, outside-stateLock side-effect batch. */
    internal fun interface PendingActionSink {
        fun add(action: () -> Unit)
    }

    /** Identity captured by every delayed action; cancellation is only an optimization. */
    internal class TimeoutRegistration(
        val owner: Any,
        val kind: TimeoutKind,
        val token: Any,
        val generation: Int,
        val execution: Long,
        val inputOwner: Any? = null,
        val outputOwner: Any? = null,
        val processingKind: ProcessingKind? = null,
        val completion: ((SpeechResult) -> Unit)? = null,
        val onCancel: (() -> Unit)? = null,
        val onFire: (TimeoutRegistration) -> Unit,
    ) {
        @Volatile
        var task: VoiceSessionTask? = null
    }

    /* Guarded by stateLock. A fired task must still find this exact registration. */
    private val activeTimeouts = mutableSetOf<TimeoutRegistration>()

    internal val isEnabled: Boolean
        get() = scheduler != null

    /** Arms one of the three recognizer budgets without changing its absolute-deadline rules. */
    internal fun armCommandLocked(
        owner: Any,
        token: Any,
        generation: Int,
        execution: Long,
        kind: TimeoutKind,
        actions: PendingActionSink,
        onFire: (TimeoutRegistration) -> Unit,
    ) {
        val delayMillis = when (kind) {
            TimeoutKind.COMMAND_INITIAL -> timeoutPolicy.commandInitialMillis
            TimeoutKind.COMMAND_UTTERANCE -> timeoutPolicy.commandUtteranceMillis
            TimeoutKind.COMMAND_FINAL_RESULT -> timeoutPolicy.commandFinalResultMillis
            else -> throw IllegalArgumentException("Not a command timeout: $kind")
        }
        addLocked(
            TimeoutRegistration(
                owner = owner,
                kind = kind,
                token = token,
                generation = generation,
                execution = execution,
                inputOwner = owner,
                onFire = onFire,
            ),
            delayMillis,
            actions,
        )
    }

    /** Arms the engine-pending or completion budget for one exact output owner. */
    internal fun armOutputLocked(
        owner: Any,
        token: Any,
        generation: Int,
        execution: Long,
        kind: TimeoutKind,
        completion: ((SpeechResult) -> Unit)?,
        actions: PendingActionSink,
        onFire: (TimeoutRegistration) -> Unit,
    ) {
        val delayMillis = when (kind) {
            TimeoutKind.TTS_START -> timeoutPolicy.ttsStartMillis
            TimeoutKind.TTS_COMPLETION -> timeoutPolicy.ttsCompletionMillis
            else -> throw IllegalArgumentException("Not an output timeout: $kind")
        }
        addLocked(
            TimeoutRegistration(
                owner = owner,
                kind = kind,
                token = token,
                generation = generation,
                execution = execution,
                outputOwner = owner,
                completion = completion,
                onFire = onFire,
            ),
            delayMillis,
            actions,
        )
    }

    /** Replaces only the processing registration for this request execution. */
    internal fun armProcessingLocked(
        token: Any,
        generation: Int,
        execution: Long,
        kind: ProcessingKind,
        onCancel: (() -> Unit)?,
        actions: PendingActionSink,
        onFire: (TimeoutRegistration) -> Unit,
    ) {
        if (scheduler == null) {
            return
        }
        cancelWhereLocked(actions) {
            it.kind == TimeoutKind.PROCESSING &&
                it.token == token &&
                it.execution == execution
        }
        val delayMillis = if (kind == ProcessingKind.NOTIFICATION) {
            timeoutPolicy.localProcessingMillis
        } else {
            timeoutPolicy.remoteProcessingMillis
        }
        addLocked(
            TimeoutRegistration(
                owner = Any(),
                kind = TimeoutKind.PROCESSING,
                token = token,
                generation = generation,
                execution = execution,
                processingKind = kind,
                onCancel = onCancel,
                onFire = onFire,
            ),
            delayMillis,
            actions,
        )
    }

    /** First real speech starts one absolute utterance budget; later partials never rearm it. */
    internal fun commandSpeechStartedLocked(
        owner: Any,
        token: Any,
        generation: Int,
        execution: Long,
        actions: PendingActionSink,
        onFire: (TimeoutRegistration) -> Unit,
    ) {
        synchronized(stateLock) {
            if (activeTimeouts.any {
                    it.inputOwner === owner &&
                        (it.kind == TimeoutKind.COMMAND_UTTERANCE ||
                            it.kind == TimeoutKind.COMMAND_FINAL_RESULT)
                }
            ) {
                return@synchronized
            }
            cancelWhereLocked(actions) {
                it.inputOwner === owner && it.kind == TimeoutKind.COMMAND_INITIAL
            }
            armCommandLocked(
                owner = owner,
                token = token,
                generation = generation,
                execution = execution,
                kind = TimeoutKind.COMMAND_UTTERANCE,
                actions = actions,
                onFire = onFire,
            )
        }
    }

    /** End-of-speech starts one short final-result budget and is itself nonterminal. */
    internal fun commandEndOfSpeechLocked(
        owner: Any,
        token: Any,
        generation: Int,
        execution: Long,
        actions: PendingActionSink,
        onFire: (TimeoutRegistration) -> Unit,
    ) {
        synchronized(stateLock) {
            if (activeTimeouts.any {
                    it.inputOwner === owner && it.kind == TimeoutKind.COMMAND_FINAL_RESULT
                }
            ) {
                return@synchronized
            }
            cancelWhereLocked(actions) {
                it.inputOwner === owner &&
                    (it.kind == TimeoutKind.COMMAND_INITIAL ||
                        it.kind == TimeoutKind.COMMAND_UTTERANCE)
            }
            armCommandLocked(
                owner = owner,
                token = token,
                generation = generation,
                execution = execution,
                kind = TimeoutKind.COMMAND_FINAL_RESULT,
                actions = actions,
                onFire = onFire,
            )
        }
    }

    /** A real onStart replaces the start budget with one completion budget, at most once. */
    internal fun outputStartedLocked(
        owner: Any,
        token: Any,
        generation: Int,
        execution: Long,
        actions: PendingActionSink,
        onFire: (TimeoutRegistration) -> Unit,
    ) {
        synchronized(stateLock) {
            val startTimeout = activeTimeouts.firstOrNull {
                it.outputOwner === owner && it.kind == TimeoutKind.TTS_START
            } ?: return@synchronized
            cancelLocked(startTimeout, actions)
            val completionAlreadyArmed = activeTimeouts.any {
                it.outputOwner === owner && it.kind == TimeoutKind.TTS_COMPLETION
            }
            if (!completionAlreadyArmed) {
                // Duplicate starts and recognizer callbacks never extend an absolute deadline.
                armOutputLocked(
                    owner = owner,
                    token = token,
                    generation = generation,
                    execution = execution,
                    kind = TimeoutKind.TTS_COMPLETION,
                    completion = startTimeout.completion,
                    actions = actions,
                    onFire = onFire,
                )
            }
        }
    }

    internal fun cancelInputLocked(owner: Any, actions: PendingActionSink) {
        cancelWhereLocked(actions) { it.inputOwner === owner }
    }

    internal fun cancelOutputLocked(owner: Any, actions: PendingActionSink) {
        cancelWhereLocked(actions) { it.outputOwner === owner }
    }

    internal fun cancelProcessingForTokenLocked(token: Any, actions: PendingActionSink) {
        cancelWhereLocked(actions) {
            it.kind == TimeoutKind.PROCESSING && it.token == token
        }
    }

    /** Records identity under stateLock; the actual scheduler call is always a pending action. */
    private fun addLocked(
        registration: TimeoutRegistration,
        delayMillis: Long,
        actions: PendingActionSink,
    ) {
        if (scheduler == null) {
            return
        }
        synchronized(stateLock) {
            activeTimeouts.add(registration)
            actions.add { armTimeout(registration, delayMillis) }
        }
    }

    private fun armTimeout(registration: TimeoutRegistration, delayMillis: Long) {
        val currentScheduler = scheduler ?: return
        val active = synchronized(stateLock) { activeTimeouts.contains(registration) }
        if (!active) {
            return
        }
        val task = try {
            currentScheduler.schedule(delayMillis) { registration.onFire(registration) }
        } catch (_: Exception) {
            // A rejected scheduler must not leave an otherwise valid turn without a fail-safe.
            registration.onFire(registration)
            return
        }
        val cancel = synchronized(stateLock) {
            if (activeTimeouts.contains(registration)) {
                registration.task = task
                false
            } else {
                true
            }
        }
        // The action may have fired, or its lease may have been retired, while schedule() ran.
        if (cancel) {
            task.cancel()
        }
    }

    internal fun cancelLocked(
        registration: TimeoutRegistration,
        actions: PendingActionSink,
    ) {
        synchronized(stateLock) {
            if (!activeTimeouts.remove(registration)) {
                return@synchronized
            }
            val task = registration.task
            val onCancel = registration.onCancel
            registration.task = null
            if (task != null) {
                actions.add { task.cancel() }
            }
            if (onCancel != null) {
                // Request-scope cancellation is idempotent and runs outside stateLock, just like
                // scheduler cancellation. Late results remain fenced even if the peer ignores it.
                actions.add { onCancel() }
            }
        }
    }

    private fun cancelWhereLocked(
        actions: PendingActionSink,
        predicate: (TimeoutRegistration) -> Boolean,
    ) {
        synchronized(stateLock) {
            activeTimeouts.filter(predicate).forEach { registration ->
                cancelLocked(registration, actions)
            }
        }
    }

    internal fun cancelAllLocked(actions: PendingActionSink) {
        cancelWhereLocked(actions) { true }
    }

    internal fun isActive(registration: TimeoutRegistration): Boolean =
        synchronized(stateLock) { activeTimeouts.contains(registration) }
}
