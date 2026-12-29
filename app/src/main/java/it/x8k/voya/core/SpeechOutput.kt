package it.x8k.voya.core

enum class SpeechResult {
    DONE,
    ERROR,
    STOPPED,
}

fun interface SpeechOutput {
    fun speak(text: String)

    fun speak(text: String, onStart: () -> Unit, onFinish: () -> Unit) {
        speakChecked(text, onStart) { onFinish() }
    }

    fun speakChecked(text: String, onStart: () -> Unit, onComplete: (SpeechResult) -> Unit) {
        onStart()
        var result = SpeechResult.ERROR
        try {
            speak(text)
            result = SpeechResult.DONE
        } finally {
            onComplete(result)
        }
    }

    fun stop() = Unit
}
