package it.x8k.voya.core

/** A cancellable unit of work returned by a [VoiceSessionScheduler]. */
fun interface VoiceSessionTask {
    fun cancel()
}

/**
 * Delayed work port kept in core so JVM tests can use a manual clock. Implementations must not
 * invoke [schedule]'s action while holding a caller's state lock.
 */
fun interface VoiceSessionScheduler {
    fun schedule(delayMillis: Long, action: () -> Unit): VoiceSessionTask
}

/** Short names for users of the generic timeout port. */
typealias TimeoutTask = VoiceSessionTask
typealias TimeoutScheduler = VoiceSessionScheduler

/**
 * Fail-safe voice-phase budgets. They are policy values, not measurements of a physical device.
 * TTS completion is per utterance/chunk; it is not a deadline for an entire notification batch.
 */
data class VoiceTimeoutPolicy(
    val acquisitionMillis: Long = DEFAULT_ACQUISITION_MILLIS,
    val ttsStartMillis: Long = DEFAULT_TTS_START_MILLIS,
    val ttsCompletionMillis: Long = DEFAULT_TTS_COMPLETION_MILLIS,
    val commandInitialMillis: Long = DEFAULT_COMMAND_INITIAL_MILLIS,
    val commandUtteranceMillis: Long = DEFAULT_COMMAND_UTTERANCE_MILLIS,
    val commandFinalResultMillis: Long = DEFAULT_COMMAND_FINAL_RESULT_MILLIS,
    val remoteProcessingMillis: Long = DEFAULT_REMOTE_PROCESSING_MILLIS,
    val localProcessingMillis: Long = DEFAULT_LOCAL_PROCESSING_MILLIS,
) {
    init {
        require(acquisitionMillis > 0L) { "Acquisition budget must be positive" }
        require(ttsStartMillis > 0L) { "TTS start budget must be positive" }
        require(ttsCompletionMillis > 0L) { "TTS completion budget must be positive" }
        require(commandInitialMillis > 0L) { "Initial command budget must be positive" }
        require(commandUtteranceMillis > 0L) { "Utterance budget must be positive" }
        require(commandFinalResultMillis > 0L) { "Final-result budget must be positive" }
        require(remoteProcessingMillis > 0L) { "Remote processing budget must be positive" }
        require(localProcessingMillis > 0L) { "Local processing budget must be positive" }
    }

    companion object {
        const val DEFAULT_ACQUISITION_MILLIS = 10_000L
        const val DEFAULT_TTS_START_MILLIS = 10_000L
        const val DEFAULT_TTS_COMPLETION_MILLIS = 30_000L
        const val DEFAULT_COMMAND_INITIAL_MILLIS = 5_000L
        const val DEFAULT_COMMAND_UTTERANCE_MILLIS = 30_000L
        const val DEFAULT_COMMAND_FINAL_RESULT_MILLIS = 5_000L
        const val DEFAULT_REMOTE_PROCESSING_MILLIS = 90_000L
        const val DEFAULT_LOCAL_PROCESSING_MILLIS = 10_000L

        val DEFAULT = VoiceTimeoutPolicy()
    }
}
