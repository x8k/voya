package it.x8k.voya.core

fun interface SpeechOutput {
    fun speak(text: String)

    fun speak(text: String, onStart: () -> Unit, onFinish: () -> Unit) {
        onStart()
        try {
            speak(text)
        } finally {
            onFinish()
        }
    }

    fun stop() = Unit
}
