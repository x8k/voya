package it.x8k.voya.platform

import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import it.x8k.voya.core.SpeechResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowTextToSpeech
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidSpeechOutputTest {
    private val context = RuntimeEnvironment.getApplication()
    private val looper = shadowOf(Looper.getMainLooper())
    private lateinit var output: AndroidSpeechOutput
    private var progressListener: UtteranceProgressListener? = null

    @Before
    fun setUp() {
        ShadowTextToSpeech.reset()
        output = AndroidSpeechOutput(context, BluetoothAudioRouter(context))
    }

    @After
    fun tearDown() {
        output.stop()
        looper.idle()
        ShadowTextToSpeech.reset()
    }

    @Test
    fun naturalDoneIsReported() {
        var result: SpeechResult? = null
        startChecked("Ciao") { result = it }

        listener().onDone("voya-command-1")
        looper.idle()

        assertEquals(SpeechResult.DONE, result)
    }

    @Test
    fun engineErrorIsReported() {
        var result: SpeechResult? = null
        startChecked("Ciao") { result = it }

        listener().onError("voya-command-1", TextToSpeech.ERROR)
        looper.idle()

        assertEquals(SpeechResult.ERROR, result)
    }

    @Test
    fun manualStopIsReported() {
        var result: SpeechResult? = null
        startChecked("Ciao") { result = it }

        output.stop()
        looper.idle()

        assertEquals(SpeechResult.STOPPED, result)
    }

    @Test
    fun replacementStopsPreviousUtterance() {
        val results = mutableListOf<SpeechResult>()
        output.speakChecked("uno", onStart = {}, onComplete = results::add)
        looper.idle()
        initializeEngine()
        output.speakChecked("due", onStart = {}, onComplete = results::add)
        looper.idle()

        assertEquals(listOf(SpeechResult.STOPPED), results)

        listener().onDone("voya-command-2")
        looper.idle()

        assertEquals(listOf(SpeechResult.STOPPED, SpeechResult.DONE), results)
    }

    @Test
    fun emptySanitizedTextCompletesWithoutEngine() {
        var result: SpeechResult? = null

        startChecked("✅") { result = it }

        assertEquals(SpeechResult.DONE, result)
        assertNull(ShadowTextToSpeech.getLastTextToSpeechInstance())
    }

    @Test
    fun legacyFinishCallbackStillRunsOnError() {
        var finished = false
        output.speak("Ciao", onStart = {}, onFinish = { finished = true })
        looper.idle()
        initializeEngine()

        listener().onError("voya-command-1", TextToSpeech.ERROR)
        looper.idle()

        assertTrue(finished)
    }

    private fun startChecked(text: String, onComplete: (SpeechResult) -> Unit) {
        output.speakChecked(text, onStart = {}, onComplete = onComplete)
        looper.idle()
        initializeEngine()
    }

    private fun initializeEngine() {
        val engine = ShadowTextToSpeech.getLastTextToSpeechInstance() ?: return
        shadowOf(engine).onInitListener.onInit(TextToSpeech.SUCCESS)
        looper.runOneTask()
        progressListener = shadowOf(engine).utteranceProgressListener
        ReflectionHelpers.setField(engine, "mUtteranceProgressListener", null)
    }

    private fun listener(): UtteranceProgressListener =
        progressListener ?: error("TTS listener non inizializzato")
}
