package it.x8k.voya.core

interface SpeechInput {
    fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit)
    fun stop()
    fun close()
}
