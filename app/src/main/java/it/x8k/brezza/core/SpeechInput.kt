package it.x8k.brezza.core

interface SpeechInput {
    fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit)
    fun stop()
    fun close()
}
