package it.x8k.voya.core

interface SpeechInput {
    fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit)

    fun startListening(
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onError: () -> Unit,
    ) {
        startListening(onTranscript, onError)
    }

    fun stop()
    fun close()
}
