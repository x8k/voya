package it.x8k.brezza.platform

import android.content.Context
import android.speech.tts.TextToSpeech
import android.os.Handler
import android.os.Looper
import it.x8k.brezza.core.SpeechOutput
import java.util.Locale

class AndroidSpeechOutput(context: Context) : SpeechOutput {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var ready = false
    private var pendingText: String? = null

    override fun speak(text: String) {
        mainHandler.post {
            val currentEngine = engine ?: TextToSpeech(appContext) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) {
                    engine?.setLanguage(Locale.ITALY)
                    pendingText?.let { speakNow(it) }
                    pendingText = null
                }
            }.also { engine = it }
            if (ready) {
                speakNow(text)
            } else {
                pendingText = text
                currentEngine.setLanguage(Locale.ITALY)
            }
        }
    }

    private fun speakNow(text: String) {
        engine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "brezza-command")
    }
}
