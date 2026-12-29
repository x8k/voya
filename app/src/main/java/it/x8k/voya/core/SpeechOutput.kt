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

    fun speakOwned(
        owner: Any,
        fence: () -> Boolean,
        text: String,
        onStart: () -> Unit,
        onComplete: (SpeechResult) -> Unit,
    ) {
        if (fence()) {
            speakChecked(text, onStart, onComplete)
        } else {
            onComplete(SpeechResult.STOPPED)
        }
    }

    /** Dispatches text already sanitized by the caller without applying cleanup again. */
    fun speakSanitizedOwned(
        owner: Any,
        fence: () -> Boolean,
        text: String,
        onStart: () -> Unit,
        onComplete: (SpeechResult) -> Unit,
    ) {
        speakOwned(owner, fence, text, onStart, onComplete)
    }

    fun stopOwned(owner: Any) {
        stop()
    }

    fun stop() = Unit
}
