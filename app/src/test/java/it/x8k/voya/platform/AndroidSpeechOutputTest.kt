package it.x8k.voya.platform

import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import it.x8k.voya.core.SpeechResult
import it.x8k.voya.core.VoiceSessionAudioRouter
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

    @Test
    fun ownedFenceIsCheckedWhenInitialPostRuns() {
        var fence = true
        var result: SpeechResult? = null
        speakOwned(Any(), { fence }, "Ciao", {}, { result = it })
        fence = false

        looper.idle()

        assertEquals(SpeechResult.STOPPED, result)
        assertNull(ShadowTextToSpeech.getLastTextToSpeechInstance())
    }

    @Test
    fun ownedFenceIsCheckedAfterEngineReadyWait() {
        var fence = true
        var result: SpeechResult? = null
        speakOwned(Any(), { fence }, "Ciao", {}, { result = it })
        looper.idle()
        val engine = ShadowTextToSpeech.getLastTextToSpeechInstance()!!
        fence = false

        initializeEngine()

        assertEquals(SpeechResult.STOPPED, result)
        assertTrue(shadowOf(engine).spokenTextList.isEmpty())
    }

    @Test
    fun staleOwnedOnStartIsSuppressed() {
        var fence = true
        var starts = 0
        speakOwned(Any(), { fence }, "Ciao", { starts += 1 }, {})
        looper.idle()
        initializeEngine()
        fence = false

        listener().onStart("voya-command-1")
        looper.idle()

        assertEquals(0, starts)
    }

    @Test
    fun naturalDoneAfterOwnedFenceLossBecomesStopped() {
        var fence = true
        var result: SpeechResult? = null
        speakOwned(Any(), { fence }, "Ciao", {}, { result = it })
        looper.idle()
        initializeEngine()
        fence = false

        listener().onDone("voya-command-1")
        looper.idle()

        assertEquals(SpeechResult.STOPPED, result)
    }

    @Test
    fun naturalErrorAfterOwnedFenceLossBecomesStopped() {
        var fence = true
        var result: SpeechResult? = null
        speakOwned(Any(), { fence }, "Ciao", {}, { result = it })
        looper.idle()
        initializeEngine()
        fence = false

        listener().onError("voya-command-1", TextToSpeech.ERROR)
        looper.idle()

        assertEquals(SpeechResult.STOPPED, result)
    }

    @Test
    fun mismatchedOwnedStopCannotStopActiveB() {
        val ownerA = EqualOwner("same")
        val ownerB = EqualOwner("same")
        var resultB: SpeechResult? = null
        var startsB = 0
        speakOwned(ownerB, { true }, "B", { startsB += 1 }, { resultB = it })
        looper.idle()
        initializeEngine()
        val engine = ShadowTextToSpeech.getLastTextToSpeechInstance()!!

        output.stopOwned(ownerA)
        looper.idle()

        assertNull(resultB)
        assertTrue(!shadowOf(engine).isStopped)
        listener().onStart("voya-command-1")
        looper.idle()
        assertEquals(1, startsB)
        listener().onDone("voya-command-1")
        looper.idle()
        assertEquals(SpeechResult.DONE, resultB)
    }

    @Test
    fun mismatchedOwnedStopCannotRemovePendingB() {
        val ownerA = Any()
        val ownerB = Any()
        var resultB: SpeechResult? = null
        speakOwned(ownerB, { true }, "B", {}, { resultB = it })
        looper.idle()
        val engine = ShadowTextToSpeech.getLastTextToSpeechInstance()!!

        output.stopOwned(ownerA)
        looper.idle()

        assertNull(resultB)
        initializeEngine()
        assertEquals(listOf("B"), shadowOf(engine).spokenTextList)
        listener().onDone("voya-command-1")
        looper.idle()
        assertEquals(SpeechResult.DONE, resultB)
    }

    @Test
    fun matchingOwnedStopStopsActiveRequest() {
        val owner = Any()
        var result: SpeechResult? = null
        speakOwned(owner, { true }, "Ciao", {}, { result = it })
        looper.idle()
        initializeEngine()
        val engine = ShadowTextToSpeech.getLastTextToSpeechInstance()!!

        output.stopOwned(owner)
        looper.idle()

        assertEquals(SpeechResult.STOPPED, result)
        assertTrue(shadowOf(engine).isStopped)
        listener().onDone("voya-command-1")
        looper.idle()
        assertEquals(SpeechResult.STOPPED, result)
    }

    @Test
    fun matchingOwnedStopRemovesPendingRequest() {
        val owner = Any()
        var result: SpeechResult? = null
        speakOwned(owner, { true }, "Ciao", {}, { result = it })
        looper.idle()
        val engine = ShadowTextToSpeech.getLastTextToSpeechInstance()!!

        output.stopOwned(owner)
        looper.idle()
        initializeEngine()

        assertEquals(SpeechResult.STOPPED, result)
        assertTrue(shadowOf(engine).spokenTextList.isEmpty())
    }

    @Test
    fun newOwnedSpeakStillReplacesActiveUtteranceGlobally() {
        val ownerA = Any()
        val ownerB = Any()
        var resultA: SpeechResult? = null
        var resultB: SpeechResult? = null
        speakOwned(ownerA, { true }, "uno", {}, { resultA = it })
        looper.idle()
        initializeEngine()
        val engine = ShadowTextToSpeech.getLastTextToSpeechInstance()!!

        speakOwned(ownerB, { true }, "due", {}, { resultB = it })
        looper.idle()

        assertEquals(SpeechResult.STOPPED, resultA)
        assertEquals(listOf("uno", "due"), shadowOf(engine).spokenTextList)
        listener().onDone("voya-command-2")
        looper.idle()
        assertEquals(SpeechResult.DONE, resultB)
    }

    @Test
    fun preSanitizedOwnedTextIsNotSanitizedAgain() {
        output.speakSanitizedOwned(Any(), { true }, "# heading", {}, {})
        looper.idle()
        initializeEngine()

        val engine = ShadowTextToSpeech.getLastTextToSpeechInstance()!!
        assertEquals(listOf("# heading"), shadowOf(engine).spokenTextList)
    }

    @Test
    fun acquireFailureCompletesErrorWithoutSendingTextToEngine() {
        output.stop()
        looper.idle()
        ShadowTextToSpeech.reset()
        progressListener = null
        val router = FakeAudioRouter().apply {
            acquireFailure = IllegalStateException("route recovery failed")
        }
        output = AndroidSpeechOutput(context, router)
        var result: SpeechResult? = null

        startChecked("Ciao") { result = it }

        assertEquals(SpeechResult.ERROR, result)
        val engine = ShadowTextToSpeech.getLastTextToSpeechInstance()!!
        assertTrue(shadowOf(engine).spokenTextList.isEmpty())
    }

    @Test
    fun releaseFailureDoesNotEscapeCompletionAndNextUtteranceRetries() {
        output.stop()
        looper.idle()
        ShadowTextToSpeech.reset()
        progressListener = null
        val router = FakeAudioRouter()
        router.releaseFailuresBeforeSuccess = 1
        output = AndroidSpeechOutput(context, router)
        val results = mutableListOf<SpeechResult>()

        startChecked("uno") { results += it }
        listener().onDone("voya-command-1")
        looper.idle()

        assertEquals(listOf(SpeechResult.DONE), results)
        assertEquals(1, router.releaseCalls)

        startChecked("due") { results += it }
        listener().onDone("voya-command-2")
        looper.idle()

        assertEquals(listOf(SpeechResult.DONE, SpeechResult.DONE), results)
        // Failure, retry before reusing the route, then the second utterance's final release.
        assertEquals(3, router.releaseCalls)
    }

    private fun speakOwned(
        owner: Any,
        fence: () -> Boolean,
        text: String,
        onStart: () -> Unit,
        onComplete: (SpeechResult) -> Unit,
    ) {
        output.speakOwned(owner, fence, text, onStart, onComplete)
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

    private class FakeAudioRouter : VoiceSessionAudioRouter {
        var releaseCalls = 0
        var releaseFailuresBeforeSuccess = 0
        var acquireFailure: RuntimeException? = null

        override fun acquire(owner: String) {
            acquireFailure?.let { throw it }
        }

        override fun release(owner: String) {
            releaseCalls += 1
            if (releaseFailuresBeforeSuccess > 0) {
                releaseFailuresBeforeSuccess -= 1
                throw IllegalStateException("release failed")
            }
        }
    }

    private data class EqualOwner(val value: String)
}
