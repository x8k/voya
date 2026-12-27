package it.x8k.brezza.platform

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import it.x8k.brezza.core.SpeechInput

class AndroidSpeechInput(
    private val context: Context,
) : SpeechInput {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null

    override fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit) {
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                onError()
                return@post
            }
            val current = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context)
                .also { recognizer = it }
            current.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onError(error: Int) {
                    onError()
                }

                override fun onResults(results: Bundle) {
                    val transcript = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                    if (transcript.isNullOrBlank()) {
                        onError()
                    } else {
                        onTranscript(transcript)
                    }
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "it-IT")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            try {
                current.startListening(intent)
            } catch (_: Exception) {
                onError()
            }
        }
    }

    override fun stop() {
        mainHandler.post {
            recognizer?.stopListening()
        }
    }

    override fun close() {
        mainHandler.post {
            recognizer?.destroy()
            recognizer = null
        }
    }
}
