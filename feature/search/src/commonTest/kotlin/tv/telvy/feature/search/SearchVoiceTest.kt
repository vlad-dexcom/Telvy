package tv.telvy.feature.search

import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.search.voice.MicPermission
import tv.telvy.feature.search.voice.MicPermissionResult
import tv.telvy.feature.search.voice.NoVoiceInput
import tv.telvy.feature.search.voice.VoiceError
import tv.telvy.feature.search.voice.VoiceEvent
import tv.telvy.feature.search.voice.VoiceInput
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** voice-search PR-V1 (§3.1, §3.2): the voice flow of [SearchViewModel] with a recording [FakeVoiceInput]. */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion aspect.
class SearchVoiceTest {
    private val source = FakeYouTubeSource().apply {
        searchResult = searchResult()
        searchSuggestionsResult = AppResult.Success(listOf("cats"))
    }
    private val history = InMemoryHistory()
    private val settings = InMemorySettings()
    private val voice = FakeVoiceInput()
    private val requests = SearchRequests()

    // AC-9: every test runs with a Verbose recording sink; no entry may contain a transcript.
    private val logs = RecordingLogSink()
    private val transcripts = mutableSetOf<String>()
    private var previousSink: LogSink = Log.sink
    private var previousLevel = Log.minLevel

    @BeforeTest
    fun installSink() {
        previousSink = Log.sink
        previousLevel = Log.minLevel
        Log.sink = logs
        Log.minLevel = LogLevel.Verbose
    }

    @AfterTest
    fun tearDown() {
        Log.sink = previousSink
        Log.minLevel = previousLevel
        Dispatchers.resetMain()
        val leaked = logs.entries.filter { entry -> transcripts.any { it in entry.message || it in entry.tag } }
        assertTrue(leaked.isEmpty(), "AC-9: log entries contain a transcript: $leaked")
    }

    private fun TestScope.viewModel(input: VoiceInput = voice): SearchViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return SearchViewModel(source, history, settings, input, requests)
    }

    private fun say(event: VoiceEvent) {
        when (event) {
            is VoiceEvent.Partial -> transcripts += event.text
            is VoiceEvent.Final -> if (event.text.isNotBlank()) transcripts += event.text.trim()
            else -> Unit
        }
        voice.send(event)
    }

    private fun TestScope.listening(vm: SearchViewModel) {
        vm.startVoice()
        runCurrent()
        assertTrue(vm.state.value.voice is VoiceUiState.Listening, "listening: ${vm.state.value.voice}")
    }

    /** AC-1: NoVoiceInput and an unavailable input give Hidden; an available one gives Idle. */
    @Test
    fun ac1AvailabilityDecidesHiddenOrIdle() = runTest {
        assertEquals(VoiceUiState.Hidden, viewModel(NoVoiceInput).state.value.voice)
        assertEquals(VoiceUiState.Hidden, viewModel(FakeVoiceInput(available = false)).state.value.voice)
        val vm = viewModel()
        assertEquals(VoiceUiState.Idle, vm.state.value.voice)

        // Re-evaluated on every Search entry.
        voice.available = false
        vm.refreshVoiceAvailability()
        assertEquals(VoiceUiState.Hidden, vm.state.value.voice)
        voice.available = true
        vm.refreshVoiceAvailability()
        assertEquals(VoiceUiState.Idle, vm.state.value.voice)
    }

    /** AC-2: Granted listens without a request. */
    @Test
    fun ac2GrantedListensWithoutRequest() = runTest {
        val vm = viewModel()
        listening(vm)
        assertEquals(0, voice.requests)
        assertEquals(1, voice.listens)
    }

    /** AC-2: NotGranted requests once, then listens on Granted. */
    @Test
    fun ac2NotGrantedRequestsThenListens() = runTest {
        voice.permission = MicPermission.NotGranted
        val vm = viewModel()
        listening(vm)
        assertEquals(listOf("request", "listen(null)"), voice.calls)
    }

    /** AC-2: NotGrantedShowRationale shows the rationale; Continue requests; Cancel returns to Idle without one. */
    @Test
    fun ac2RationaleBeforeRequest() = runTest {
        voice.permission = MicPermission.NotGrantedShowRationale
        val vm = viewModel()
        vm.startVoice()
        advanceUntilIdle()
        assertEquals(VoiceUiState.Rationale, vm.state.value.voice)
        assertTrue(voice.calls.isEmpty())
        vm.cancelVoice()
        advanceUntilIdle()
        assertEquals(VoiceUiState.Idle, vm.state.value.voice)
        assertTrue(voice.calls.isEmpty())

        vm.startVoice()
        vm.confirmVoiceRationale()
        runCurrent()
        assertEquals(listOf("request", "listen(null)"), voice.calls)
        assertTrue(vm.state.value.voice is VoiceUiState.Listening)
    }

    /** AC-3: Denied → Idle with the denied message; Blocked → PermissionBlocked; Open settings calls it once. */
    @Test
    fun ac3DeniedAndBlocked() = runTest {
        voice.permission = MicPermission.NotGranted
        voice.requestResult = MicPermissionResult.Denied
        val vm = viewModel()
        vm.startVoice()
        advanceUntilIdle()
        assertEquals(VoiceUiState.Idle, vm.state.value.voice)
        assertTrue(vm.state.value.voicePermissionDenied)
        assertEquals(0, voice.listens)

        voice.requestResult = MicPermissionResult.Blocked
        vm.startVoice()
        advanceUntilIdle()
        assertEquals(VoiceUiState.PermissionBlocked, vm.state.value.voice)
        assertFalse(vm.state.value.voicePermissionDenied)
        vm.openMicSettings()
        assertEquals(1, voice.calls.count { it == "settings" })
        assertEquals(0, voice.listens)
        assertEquals(VoiceUiState.PermissionBlocked, vm.state.value.voice)

        // §7 decision 2: no settings activity → the blocked panel is dismissed.
        voice.settingsResult = false
        vm.openMicSettings()
        assertEquals(VoiceUiState.Idle, vm.state.value.voice)
    }

    /** AC-4: without startVoice nothing requests the permission or listens. */
    @Test
    fun ac4NothingWithoutStartVoice() = runTest {
        voice.permission = MicPermission.NotGranted
        val vm = viewModel()
        vm.refreshVoiceAvailability()
        vm.onQueryChange("cats")
        vm.submit()
        vm.cancelVoice()
        advanceUntilIdle()
        assertTrue(voice.calls.none { it == "request" || it.startsWith("listen(") }, "calls: ${voice.calls}")
    }

    /** AC-5: partials update the field without suggestions; Final submits once and writes history when enabled. */
    @Test
    fun ac5PartialsThenFinalSubmits() = runTest {
        val vm = viewModel()
        val queries = mutableListOf<String>()
        backgroundScope.launch { vm.state.collect { queries += it.query } }
        listening(vm)
        say(VoiceEvent.Ready)
        say(VoiceEvent.Partial("ca"))
        runCurrent()
        assertEquals("ca", vm.state.value.query)
        say(VoiceEvent.Partial("cats"))
        advanceTimeBy(SearchViewModel.SuggestionDebounce * 2)
        runCurrent()
        assertEquals(VoiceUiState.Listening("cats", 0f), vm.state.value.voice)
        say(VoiceEvent.Final("cats"))
        advanceUntilIdle()
        assertEquals(listOf("", "ca", "cats"), queries.distinct())
        assertTrue(source.calls.none { it.startsWith("searchSuggestions(") }, "calls: ${source.calls}")
        assertEquals(listOf("search(cats, All, false)"), source.calls.filter { it.startsWith("search(") })
        assertEquals(listOf("cats"), history.entries.value)
        assertEquals(VoiceUiState.Idle, vm.state.value.voice)
        assertEquals("cats", vm.state.value.submittedQuery)
    }

    /** AC-5: no history when SearchHistoryEnabled is false; a blank Final is NoMatch and searches nothing. */
    @Test
    fun ac5HistorySettingAndBlankFinal() = runTest {
        settings.set(AppSettings.SearchHistoryEnabled, false)
        val vm = viewModel()
        listening(vm)
        say(VoiceEvent.Final("dogs"))
        advanceUntilIdle()
        assertEquals(1, source.calls.count { it.startsWith("search(dogs") })
        assertTrue(history.entries.value.isEmpty())

        listening(vm)
        say(VoiceEvent.Final("  "))
        advanceUntilIdle()
        assertEquals(VoiceUiState.Failed(VoiceError.NoMatch), vm.state.value.voice)
        assertEquals(1, source.calls.count { it.startsWith("search(") })
    }

    /** AC-6: each VoiceError maps to its state; Retry from Failed starts a new listen. */
    @Test
    fun ac6ErrorMapping() = runTest {
        val vm = viewModel()
        VoiceError.entries.forEach { error ->
            voice.available = true
            vm.refreshVoiceAvailability()
            listening(vm)
            say(VoiceEvent.Failed(error))
            advanceUntilIdle()
            val expected = when (error) {
                VoiceError.PermissionDenied -> VoiceUiState.PermissionBlocked
                VoiceError.Unavailable -> VoiceUiState.Hidden
                else -> VoiceUiState.Failed(error)
            }
            assertEquals(expected, vm.state.value.voice, "$error")
            if (error == VoiceError.Unavailable) {
                vm.refreshVoiceAvailability()
            } else {
                vm.cancelVoice()
            }
        }
        listening(vm)
        say(VoiceEvent.Failed(VoiceError.Network))
        advanceUntilIdle()
        val listens = voice.listens
        vm.startVoice() // Retry
        runCurrent()
        assertEquals(listens + 1, voice.listens)
        assertTrue(vm.state.value.voice is VoiceUiState.Listening)
    }

    /** AC-7: cancelVoice cancels the collector and restores the text typed before listening. */
    @Test
    fun ac7CancelRestoresText() = runTest {
        val vm = viewModel()
        vm.onQueryChange("before")
        listening(vm)
        say(VoiceEvent.Partial("spoken words"))
        runCurrent()
        assertEquals("spoken words", vm.state.value.query)
        vm.cancelVoice()
        advanceUntilIdle()
        assertEquals(1, voice.cancellations)
        assertEquals("before", vm.state.value.query)
        assertEquals(VoiceUiState.Idle, vm.state.value.voice)
        assertTrue(source.calls.none { it.startsWith("search(") })
    }

    /** AC-7: clearing the ViewModel (onCleared) cancels the collector. */
    @Test
    fun ac7ClearedViewModelCancels() = runTest {
        val vm = viewModel()
        listening(vm)
        val store = ViewModelStore()
        store.put("search", vm)
        store.clear()
        runCurrent()
        assertEquals(1, voice.cancellations)
    }

    /** AC-7: a session longer than VoiceSessionLimit is cancelled with Failed(Timeout). */
    @Test
    fun ac7SessionLimit() = runTest {
        val vm = viewModel()
        vm.onQueryChange("typed")
        listening(vm)
        say(VoiceEvent.Partial("never ends"))
        advanceTimeBy(SearchViewModel.VoiceSessionLimit - 1.milliseconds)
        runCurrent()
        assertTrue(vm.state.value.voice is VoiceUiState.Listening)
        advanceTimeBy(2.milliseconds)
        runCurrent()
        assertEquals(VoiceUiState.Failed(VoiceError.Timeout), vm.state.value.voice)
        assertEquals(1, voice.cancellations)
        assertEquals("typed", vm.state.value.query)
    }

    /** AC-8: languageTag is the UI language when set, else null. */
    @Test
    fun ac8LanguageTag() = runTest {
        val vm = viewModel()
        listening(vm)
        vm.cancelVoice()
        settings.set(AppSettings.UiLanguage, "ru")
        listening(vm)
        vm.cancelVoice()
        settings.set(AppSettings.UiLanguage, "en")
        listening(vm)
        vm.cancelVoice()
        assertEquals(listOf("listen(null)", "listen(ru)", "listen(en)"), voice.calls)
    }

    /** AC-9: toString of transcript-carrying types hides the text. */
    @Test
    fun ac9ToStringHidesTranscripts() = runTest {
        assertEquals("Partial(length=5)", VoiceEvent.Partial("hello").toString())
        assertEquals("Final(length=5)", VoiceEvent.Final("hello").toString())
        assertFalse("hello" in VoiceUiState.Listening("hello", 0.5f).toString())
        val vm = viewModel()
        listening(vm)
        say(VoiceEvent.Partial("secret words"))
        runCurrent()
        assertFalse("secret" in vm.state.value.toString(), vm.state.value.toString())
        assertFalse("secret" in SearchRequest.ExternalQuery("secret").toString())
    }

    /** AC-11 (ViewModel part): a pending StartVoice is consumed by the shown screen and starts voice input. */
    @Test
    fun ac11StartVoiceRequest() = runTest {
        val vm = viewModel()
        requests.post(SearchRequest.StartVoice)
        backgroundScope.launch { vm.handleRequests() }
        runCurrent()
        assertTrue(vm.state.value.voice is VoiceUiState.Listening)
        assertEquals(null, requests.pending.value)
    }

    /** AC-19: an ExternalQuery is submitted once without writing history, and is consumed. */
    @Test
    fun ac19ExternalQueryWritesNoHistory() = runTest {
        val vm = viewModel()
        requests.post(SearchRequest.ExternalQuery("cats"))
        backgroundScope.launch { vm.handleRequests() }
        runCurrent() // advanceUntilIdle alone does not run backgroundScope work
        advanceUntilIdle()
        assertEquals(listOf("search(cats, All, false)"), source.calls.filter { it.startsWith("search(") })
        assertTrue(history.entries.value.isEmpty())
        assertEquals(null, requests.pending.value)
    }

    /** SearchRequests is a single slot with compare-and-clear consume. */
    @Test
    fun searchRequestsSingleSlot() {
        val slot = SearchRequests()
        val older = SearchRequest.ExternalQuery("a")
        slot.post(older)
        slot.post(SearchRequest.StartVoice)
        slot.consume(older)
        assertEquals(SearchRequest.StartVoice, slot.pending.value)
        slot.consume(SearchRequest.StartVoice)
        assertEquals(null, slot.pending.value)
    }
}
