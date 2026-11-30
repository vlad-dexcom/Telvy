package tv.telvy

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.IntentFilter
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSpeechRecognizer
import org.robolectric.shadows.ShadowSpeechRecognizerImpl
import tv.telvy.app.ExternalNavigation
import tv.telvy.app.PlayerActivityHolder
import tv.telvy.app.voice.AndroidVoiceInput
import tv.telvy.app.voice.VoiceActivityHolder
import tv.telvy.core.ui.VideoBrandingProvider
import tv.telvy.data.updater.UpdateService
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.home.HomeViewModel
import tv.telvy.feature.search.SearchRequest
import tv.telvy.feature.search.SearchRequests
import tv.telvy.feature.search.voice.MicPermission
import tv.telvy.feature.search.voice.MicPermissionResult
import tv.telvy.feature.search.voice.VoiceError
import tv.telvy.feature.search.voice.VoiceEvent
import tv.telvy.feature.search.voice.VoiceInput
import tv.telvy.feature.update.UpdateViewModel
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Records `cancel()`, which Robolectric does not shadow. From API 36 `SpeechRecognizer` is a proxy that delegates to
 * the hidden `SpeechRecognizerImpl`, so this shadows the implementation.
 */
@Implements(className = "android.speech.SpeechRecognizerImpl", isInAndroidSdk = false)
class CancelRecordingSpeechRecognizer : ShadowSpeechRecognizerImpl() {
    @Implementation
    fun cancel() {
        cancels++
    }

    companion object {
        var cancels = 0
    }
}

/**
 * voice-search PR-V1 (§3.3, §3.4): AndroidVoiceInput over the platform SpeechRecognizer (AC-13), MainActivity's
 * onStop (AC-14) and onSearchRequested (AC-12). A plain Application keeps the app graph out; Koin binds what
 * TelvyApp resolves at startup (as MainActivityIntentTest) plus the voice objects.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, shadows = [CancelRecordingSpeechRecognizer::class])
class VoiceInputTest {
    private val context = RuntimeEnvironment.getApplication()
    private val holder = VoiceActivityHolder()
    private val requests = SearchRequests()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val events = mutableListOf<VoiceEvent>()

    @BeforeTest
    fun startKoinGraph() {
        ShadowSpeechRecognizer.reset()
        CancelRecordingSpeechRecognizer.cancels = 0
        startKoin {
            modules(
                module {
                    viewModel { UpdateViewModel(UpdateService.Disabled) }
                    viewModel {
                        HomeViewModel(FakeYouTubeSource(), auth = { error("guest") }, youtube = { error("guest") })
                    }
                    single { PlayerActivityHolder() }
                    single { VideoBrandingProvider.None }
                    single { holder }
                    single<VoiceInput> { AndroidVoiceInput(context, get()) }
                    single { requests }
                    // voice-search §3.5: observed by TelvyApp.
                    single { ExternalNavigation() }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        stopKoin()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun mainActivity(): ActivityController<MainActivity> =
        Robolectric.buildActivity(MainActivity::class.java).setup()

    private fun listen(input: VoiceInput, languageTag: String? = null): Job {
        val job = scope.launch { input.listen(languageTag).collect { events += it } }
        idle()
        return job
    }

    private fun recognizer(): ShadowSpeechRecognizer =
        Shadow.extract(ShadowSpeechRecognizer.getLatestSpeechRecognizer())

    private fun results(text: String) = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
    }

    /** AC-12: onSearchRequested returns true, posts StartVoice and starts no system search dialog. */
    @Test
    fun ac12OnSearchRequestedPostsStartVoice() {
        val activity = mainActivity().get()
        assertTrue(activity.onSearchRequested())
        assertEquals(SearchRequest.StartVoice, requests.pending.value)
        requests.consume(SearchRequest.StartVoice)
        assertTrue(activity.onSearchRequested(null))
        assertEquals(SearchRequest.StartVoice, requests.pending.value)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    /** AC-13: the recognizer intent carries exactly the §3.3 extras; EXTRA_LANGUAGE only with a tag. */
    @Test
    fun ac13RecognizerIntentExtras() {
        val input = AndroidVoiceInput(context, holder)
        val base = setOf(
            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
            RecognizerIntent.EXTRA_PARTIAL_RESULTS,
            RecognizerIntent.EXTRA_MAX_RESULTS,
            RecognizerIntent.EXTRA_CALLING_PACKAGE,
        )
        listen(input).cancel()
        idle()
        val intent = recognizer().lastRecognizerIntent
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, intent.action)
        assertEquals(base, intent.extras!!.keySet())
        val model = intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL)
        assertEquals(RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH, model)
        assertTrue(intent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false))
        assertEquals(1, intent.getIntExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 0))
        assertEquals(context.packageName, intent.getStringExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE))
        assertNull(intent.data)

        listen(input, "ru").cancel()
        idle()
        val withLanguage = recognizer().lastRecognizerIntent
        assertEquals(base + RecognizerIntent.EXTRA_LANGUAGE, withLanguage.extras!!.keySet())
        assertEquals("ru", withLanguage.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
    }

    /** AC-13: every SpeechRecognizer.ERROR_* constant of the compile SDK maps as in §3.3. */
    @Test
    fun ac13ErrorMapping() {
        val expected = mapOf(
            "ERROR_NO_MATCH" to VoiceError.NoMatch,
            "ERROR_SPEECH_TIMEOUT" to VoiceError.Timeout,
            "ERROR_NETWORK" to VoiceError.Network,
            "ERROR_NETWORK_TIMEOUT" to VoiceError.Network,
            "ERROR_SERVER" to VoiceError.Network,
            "ERROR_SERVER_DISCONNECTED" to VoiceError.Network,
            "ERROR_RECOGNIZER_BUSY" to VoiceError.Busy,
            "ERROR_TOO_MANY_REQUESTS" to VoiceError.Busy,
            "ERROR_AUDIO" to VoiceError.Audio,
            "ERROR_INSUFFICIENT_PERMISSIONS" to VoiceError.PermissionDenied,
            "ERROR_LANGUAGE_NOT_SUPPORTED" to VoiceError.Other,
            "ERROR_LANGUAGE_UNAVAILABLE" to VoiceError.Other,
        )
        val constants = SpeechRecognizer::class.java.fields
            .filter { it.name.startsWith("ERROR_") && it.type == Int::class.javaPrimitiveType }
            .associate { it.name to it.getInt(null) }
        assertTrue(expected.keys.all { it in constants }, "missing constants: ${expected.keys - constants.keys}")
        val input = AndroidVoiceInput(context, holder)
        constants.forEach { (name, code) ->
            events.clear()
            val job = listen(input)
            recognizer().triggerOnError(code)
            idle()
            assertEquals(listOf<VoiceEvent>(VoiceEvent.Failed(expected[name] ?: VoiceError.Other)), events, name)
            assertTrue(job.isCompleted, "$name completes the flow")
            assertTrue(recognizer().isDestroyed, "$name destroys the recognizer")
        }
    }

    /** AC-13: partial and final results, then completion; the recognizer is destroyed. */
    @Test
    fun ac13ResultsAndCompletion() {
        val job = listen(AndroidVoiceInput(context, holder))
        val shadow = recognizer()
        shadow.triggerOnReadyForSpeech(Bundle())
        shadow.triggerOnRmsChanged(4f)
        shadow.triggerOnPartialResults(results("ca"))
        shadow.triggerOnResults(results("cats"))
        idle()
        assertEquals(
            listOf(VoiceEvent.Ready, VoiceEvent.Level(0.5f), VoiceEvent.Partial("ca"), VoiceEvent.Final("cats")),
            events,
        )
        assertTrue(job.isCompleted)
        assertTrue(shadow.isDestroyed)
    }

    /** AC-13: cancelling the collector calls cancel() and destroy() on the recognizer. */
    @Test
    fun ac13CancellingStopsTheRecognizer() {
        val job = listen(AndroidVoiceInput(context, holder))
        val shadow = recognizer()
        assertFalse(shadow.isDestroyed)
        job.cancel()
        idle()
        assertEquals(1, CancelRecordingSpeechRecognizer.cancels)
        assertTrue(shadow.isDestroyed)
        assertTrue(events.isEmpty())
    }

    /** AC-13: isAvailable follows the package manager's RecognitionService entries. */
    @Test
    fun ac13AvailabilityFollowsPackageManager() {
        val input = AndroidVoiceInput(context, holder)
        assertFalse(input.isAvailable())
        val service = ComponentName("com.example.speech", "com.example.speech.Recognizer")
        shadowOf(context.packageManager).apply {
            addServiceIfNotPresent(service)
            addIntentFilterForService(service, IntentFilter(RecognitionService.SERVICE_INTERFACE))
        }
        assertTrue(input.isAvailable())
    }

    /** §3.3: permission state comes from the attached activity; without an activity a request is Denied. */
    @Test
    fun permissionStateWithoutPrompt() {
        val input = AndroidVoiceInput(context, holder)
        assertEquals(MicPermission.NotGranted, input.micPermission())
        var result: MicPermissionResult? = null
        scope.launch { result = input.requestMicPermission() }
        idle()
        assertEquals(MicPermissionResult.Denied, result)
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        assertEquals(MicPermission.Granted, input.micPermission())
    }

    /** AC-14: MainActivity.onStop while listening stops the session and destroys the recognizer. */
    @Test
    fun ac14OnStopCancelsTheSession() {
        val controller = mainActivity()
        val input: VoiceInput = AndroidVoiceInput(context, holder)
        val job = listen(input)
        val shadow = recognizer()
        assertFalse(shadow.isDestroyed)
        controller.pause().stop()
        idle()
        assertTrue(shadow.isDestroyed)
        assertTrue(job.isCompleted)
        assertEquals(listOf<VoiceEvent>(VoiceEvent.Failed(VoiceError.Other)), events)
        controller.destroy()
    }

    /** §3.3: MainActivity attaches the holder (permission launcher) and detaches it on destroy. */
    @Test
    fun holderFollowsMainActivity() {
        val controller = mainActivity()
        val activity: ComponentActivity = controller.get()
        assertTrue(holderActivity() === activity)
        controller.pause().stop().destroy()
        assertNull(holderActivity())
    }

    private fun holderActivity(): ComponentActivity? =
        VoiceActivityHolder::class.java.getDeclaredField("activity").apply { isAccessible = true }.get(holder)
            as ComponentActivity?
}
