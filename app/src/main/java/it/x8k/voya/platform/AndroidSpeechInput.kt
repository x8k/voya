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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AndroidSpeechInput internal constructor(
    private val context: Context,
    private val recognizerFactory: RecognizerFactory,
    private val recognitionAvailable: () -> Boolean,
) : SpeechInput {
    constructor(context: Context) : this(
        context,
        RecognizerFactory {
            SystemRecognizerController(SpeechRecognizer.createSpeechRecognizer(context))
        },
        { SpeechRecognizer.isRecognitionAvailable(context) },
    )

    internal interface RecognizerController {
        fun setRecognitionListener(listener: RecognitionListener)
        fun startListening(intent: Intent)
        fun stopListening()
        fun destroy()
    }

    internal fun interface RecognizerFactory {
        fun create(): RecognizerController
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger(0)
    private val closed = AtomicBoolean(false)
    private var recognizer: RecognizerController? = null

    override fun startListening(onTranscript: (String) -> Unit, onError: () -> Unit) {
        startListening(onTranscript, {}, onError)
    }

    override fun startListening(
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onError: () -> Unit,
    ) {
        if (closed.get()) {
            return
        }
        val requestGeneration = generation.incrementAndGet()
        mainHandler.post {
            if (!isCurrent(requestGeneration)) {
                return@post
            }
            try {
                val previous = recognizer
                previous?.destroy()
                recognizer = null
            } catch (_: Exception) {
                postError(requestGeneration, onError)
                return@post
            }
            if (!isCurrent(requestGeneration)) {
                return@post
            }
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                postError(requestGeneration, onError)
                return@post
            }
            if (!recognitionAvailable()) {
                postError(requestGeneration, onError)
                return@post
            }
            try {
                if (!isCurrent(requestGeneration)) {
                    return@post
                }
                val current = recognizerFactory.create()
                    .also { recognizer = it }
                current.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit

                    override fun onPartialResults(partialResults: Bundle?) {
                        val transcript = partialResults.transcript() ?: return
                        mainHandler.post {
                            if (isCurrent(requestGeneration)) {
                                onPartialTranscript(transcript)
                            }
                        }
                    }

                    override fun onError(error: Int) {
                        postError(requestGeneration, onError)
                    }

                    override fun onResults(results: Bundle) {
                        val transcript = results.transcript()
                        mainHandler.post {
                            if (!isCurrent(requestGeneration)) {
                                return@post
                            }
                            if (transcript.isNullOrBlank()) {
                                onError()
                            } else {
                                onTranscript(transcript)
                            }
                        }
                    }
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "it-IT")
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                if (!isCurrent(requestGeneration)) {
                    return@post
                }
                current.startListening(intent)
            } catch (_: Exception) {
                postError(requestGeneration, onError)
            }
        }
    }

    override fun stop() {
        val stopGeneration = generation.incrementAndGet()
        mainHandler.post {
            if (isCurrent(stopGeneration)) {
                recognizer?.stopListening()
            }
        }
    }

    override fun close() {
        if (closed.getAndSet(true)) {
            return
        }
        generation.incrementAndGet()
        mainHandler.post {
            recognizer?.destroy()
            recognizer = null
        }
    }

    private fun postError(requestGeneration: Int, onError: () -> Unit) {
        mainHandler.post {
            if (isCurrent(requestGeneration)) {
                onError()
            }
        }
    }

    private fun isCurrent(requestGeneration: Int): Boolean =
        !closed.get() && generation.get() == requestGeneration

    private fun Bundle?.transcript(): String? =
        this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            ?.trim()
            ?.ifEmpty { null }

    private class SystemRecognizerController(
        private val recognizer: SpeechRecognizer,
    ) : RecognizerController {
        override fun setRecognitionListener(listener: RecognitionListener) {
            recognizer.setRecognitionListener(listener)
        }

        override fun startListening(intent: Intent) {
            recognizer.startListening(intent)
        }

        override fun stopListening() {
            recognizer.stopListening()
        }

        override fun destroy() {
            recognizer.destroy()
        }
    }
}
