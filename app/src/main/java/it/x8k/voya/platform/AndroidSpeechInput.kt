package it.x8k.voya.platform

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import it.x8k.voya.core.SpeechInput

class AndroidSpeechInput(
    private val context: Context,
) : SpeechInput {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var generation = 0

    override fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit) {
        startListening(onTranscript, {}, onError)
    }

    override fun startListening(
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onError: () -> Unit,
    ) {
        mainHandler.post {
            val currentGeneration = ++generation
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                onError()
                return@post
            }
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
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onPartialResults(partialResults: Bundle?) {
                    if (currentGeneration != generation) {
                        return
                    }
                    partialResults.transcript()?.let(onPartialTranscript)
                }

                override fun onError(error: Int) {
                    if (currentGeneration == generation) {
                        onError()
                    }
                }

                override fun onResults(results: Bundle) {
                    if (currentGeneration != generation) {
                        return
                    }
                    val transcript = results.transcript()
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
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            try {
                current.startListening(intent)
            } catch (_: Exception) {
                if (currentGeneration == generation) {
                    onError()
                }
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
            generation += 1
            recognizer?.destroy()
            recognizer = null
        }
    }

    private fun Bundle?.transcript(): String? =
        this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            ?.trim()
            ?.ifEmpty { null }
}
