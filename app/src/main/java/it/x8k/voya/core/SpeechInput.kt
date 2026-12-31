package it.x8k.voya.core

/**
 * Owned speech operations use owner identity. A `startOwned` fence must be a nonblocking atomic
 * state check: it must not acquire locks or call external code, because implementations may evaluate
 * it while publishing owner/generation state. Read the fenced state from a volatile or atomic
 * snapshot.
 */
interface SpeechInput {
    fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit)

    fun startListening(
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onError: () -> Unit,
    ) {
        startListening(onTranscript, onError)
    }

    fun startOwned(
        owner: Any,
        fence: () -> Boolean,
        onTranscript: (String) -> Unit,
        onError: () -> Unit,
    ) {
        startOwned(owner, fence, onTranscript, {}, onError)
    }

    fun startOwned(
        owner: Any,
        fence: () -> Boolean,
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onError: () -> Unit,
    ) {
        if (fence()) {
            startListening(onTranscript, onPartialTranscript, onError)
        }
    }

    /**
     * Additive nonterminal speech-phase callbacks. The default delegates to the previous command
     * overload, not the partial/barge-in overload, so existing fakes retain their routing.
     */
    fun startOwned(
        owner: Any,
        fence: () -> Boolean,
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onError: () -> Unit,
        onBeginningOfSpeech: () -> Unit,
        onEndOfSpeech: () -> Unit,
    ) {
        startOwned(owner, fence, onTranscript, onError)
    }

    fun stopOwned(owner: Any) {
        stop()
    }

    /** Failure/timeout path: stop and release the exact owned recognizer when supported. */
    fun cancelOwned(owner: Any) {
        stopOwned(owner)
    }

    fun stop()
    fun close()
}
