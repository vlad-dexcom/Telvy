package tv.telvy.feature.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.api.SearchResult
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

internal fun videoItem(n: Int): ContentItem = ContentItem.VideoItem(
    Video(
        id = VideoId("v" + n.toString().padStart(10, '0')),
        title = "Result $n",
        channel = ChannelRef(ChannelId("UC" + "c".repeat(22)), "Channel"),
        duration = null,
        viewCount = null,
        publishedAt = null,
        thumbnails = emptyList(),
        isLive = false,
    ),
)

internal fun searchResult(
    items: List<ContentItem> = listOf(videoItem(1)),
    next: String? = null,
    suggestion: String? = null,
    isCorrected: Boolean = false,
): AppResult<SearchResult> = AppResult.Success(SearchResult(items, next?.let(::PageToken), suggestion, isCorrected))

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
    private val source = FakeYouTubeSource().apply {
        searchResult = searchResult()
        searchSuggestionsResult = AppResult.Success(listOf("cats", "cat videos"))
    }
    private val history = InMemoryHistory()
    private val settings = InMemorySettings()

    // AC-22: every test runs with a Verbose recording sink; no entry may contain anything that was typed.
    private val logs = RecordingLogSink()
    private val typed = mutableSetOf<String>()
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
        val leaked = logs.entries.filter { entry -> typed.any { it in entry.message || it in entry.tag } }
        assertTrue(leaked.isEmpty(), "AC-22: log entries contain the query: $leaked")
    }

    private fun TestScope.viewModel(): SearchViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return SearchViewModel(source, history, settings)
    }

    private fun SearchViewModel.type(text: String) {
        if (text.isNotBlank()) typed += text.trim()
        onQueryChange(text)
    }

    /** AC-17: trims, collapses whitespace, truncates to 200 characters. */
    @Test
    fun ac17Normalization() {
        assertEquals("a b c", normalizeQuery("  a \t  b\n c  "))
        assertEquals(200, normalizeQuery("x".repeat(250)).length)
        assertEquals("x".repeat(199), normalizeQuery("x".repeat(199) + " y"))
        assertEquals("", normalizeQuery(" \t\n "))
    }

    /** AC-17: a blank query is never submitted; others are submitted normalized. */
    @Test
    fun ac17BlankQueryIsNotSubmitted() = runTest {
        val vm = viewModel()
        vm.type("   ")
        vm.submit()
        advanceUntilIdle()
        assertTrue(source.calls.none { it.startsWith("search(") })
        assertNull(vm.state.value.results)

        vm.type("  kotlin   tv ")
        vm.submit()
        advanceUntilIdle()
        assertEquals("search(kotlin tv, All, false)", source.calls.last())
        assertEquals("kotlin tv", vm.state.value.submittedQuery)
    }

    /** AC-17: Cyrillic text is kept as typed (only whitespace is normalized) and reaches the source unchanged. */
    @Test
    fun ac17CyrillicQueryIsSubmittedUnchanged() = runTest {
        source.searchSuggestionsResult = AppResult.Success(listOf("котики смешные"))
        val vm = viewModel()
        vm.type("  котики \t ")
        advanceUntilIdle()
        assertEquals("searchSuggestions(котики)", source.calls.last())
        assertEquals(listOf("котики смешные"), vm.state.value.suggestions)
        vm.submit()
        advanceUntilIdle()
        assertEquals("search(котики, All, false)", source.calls.last())
        assertEquals("котики", vm.state.value.submittedQuery)
        assertEquals(listOf("котики"), history.entries.value)
    }

    /** AC-18: nothing before SuggestionDebounce; a newer keystroke cancels the older request. */
    @Test
    fun ac18SuggestionsAreDebounced() = runTest {
        val vm = viewModel()
        vm.type("a")
        advanceTimeBy(SearchViewModel.SuggestionDebounce - 1.milliseconds)
        runCurrent()
        assertTrue(source.calls.isEmpty())
        vm.type("ab")
        advanceTimeBy(SearchViewModel.SuggestionDebounce - 1.milliseconds)
        runCurrent()
        assertTrue(source.calls.isEmpty())
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(listOf("searchSuggestions(ab)"), source.calls)
        assertEquals(listOf("cats", "cat videos"), vm.state.value.suggestions)

        vm.type("  ")
        advanceUntilIdle()
        assertEquals(emptyList(), vm.state.value.suggestions)
        assertEquals(1, source.calls.size)
    }

    /** AC-18: no request at all when SearchSuggestionsEnabled = false. */
    @Test
    fun ac18NoSuggestionsWhenDisabled() = runTest {
        settings.set(AppSettings.SearchSuggestionsEnabled, false)
        val vm = viewModel()
        vm.type("ab")
        advanceUntilIdle()
        assertTrue(source.calls.isEmpty())
        assertEquals(emptyList(), vm.state.value.suggestions)
    }

    /** AC-18: a failure gives an empty list and no error state. */
    @Test
    fun ac18FailureGivesEmptySuggestions() = runTest {
        source.searchSuggestionsResult = AppResult.Failure(AppError.Network("suggestions for secret query"))
        val vm = viewModel()
        vm.type("secret query")
        advanceUntilIdle()
        assertEquals(listOf("searchSuggestions(secret query)"), source.calls)
        assertEquals(emptyList(), vm.state.value.suggestions)
        assertNull(vm.state.value.results)
    }

    /** AC-19: submit calls search(query, filter) and writes history only when SearchHistoryEnabled. */
    @Test
    fun ac19SubmitWritesHistoryOnlyWhenEnabled() = runTest {
        val vm = viewModel()
        vm.type("first")
        vm.submit()
        advanceUntilIdle()
        assertEquals("search(first, All, false)", source.calls.last())
        assertEquals(listOf("first"), history.entries.value)
        assertEquals(listOf(videoItem(1)), vm.state.value.results?.items)

        settings.set(AppSettings.SearchHistoryEnabled, false)
        vm.type("second")
        vm.submit()
        advanceUntilIdle()
        assertEquals("search(second, All, false)", source.calls.last())
        assertEquals(listOf("first"), history.entries.value)
    }

    /** AC-19: setFilter re-runs the submitted query with the new filter; loadMore uses next. */
    @Test
    fun ac19FilterAndPaging() = runTest {
        source.searchResult = searchResult(next = "page2")
        val vm = viewModel()
        vm.setFilter(SearchFilter.Channels)
        advanceUntilIdle()
        assertTrue(source.calls.none { it.startsWith("search(") }, "no query submitted yet")

        vm.type("music")
        vm.submit()
        advanceUntilIdle()
        assertEquals("search(music, Channels, false)", source.calls.last())
        vm.setFilter(SearchFilter.Videos)
        advanceUntilIdle()
        assertEquals("search(music, Videos, false)", source.calls.last())
        source.searchResult = searchResult(listOf(videoItem(2)))
        vm.loadMore()
        advanceUntilIdle()
        assertEquals("search(music, Videos, true)", source.calls.last())
        assertEquals(listOf(videoItem(1), videoItem(2)), vm.state.value.results?.items)
        assertEquals(true, vm.state.value.results?.endReached)
    }

    /** AC-19: the correction maps to "Showing results for"/"Did you mean", and selecting it submits that text. */
    @Test
    fun ac19Correction() = runTest {
        source.searchResult = searchResult(suggestion = "kotlin", isCorrected = true)
        val vm = viewModel()
        vm.type("kotiln")
        vm.submit()
        advanceUntilIdle()
        assertEquals(SearchCorrection("kotlin", isCorrected = true), vm.state.value.correction)

        source.searchResult = searchResult(suggestion = "kotlin flow", isCorrected = false)
        vm.type("kotlin flwo")
        vm.submit()
        advanceUntilIdle()
        val correction = vm.state.value.correction
        assertEquals(SearchCorrection("kotlin flow", isCorrected = false), correction)

        source.searchResult = searchResult()
        vm.submit(correction!!.text)
        advanceUntilIdle()
        assertEquals("search(kotlin flow, All, false)", source.calls.last())
        assertNull(vm.state.value.correction)
        assertEquals("kotlin flow", vm.state.value.query)
    }

    /** AC-19: a failed search keeps an error with retry; AC-22: its log entry carries only the error type. */
    @Test
    fun ac19FailedSearchRetries() = runTest {
        source.searchResult = AppResult.Failure(AppError.Http(500, "GET /results?search_query=private+words"))
        val vm = viewModel()
        vm.type("private words")
        vm.submit()
        advanceUntilIdle()
        assertEquals(AppError.Http(500, "GET /results?search_query=private+words"), vm.state.value.results?.error)
        assertTrue(logs.entries.any { "Http" in it.message })

        source.searchResult = searchResult()
        vm.retry()
        advanceUntilIdle()
        assertNull(vm.state.value.results?.error)
        assertEquals(2, source.calls.count { it == "search(private words, All, false)" })
    }

    /** History is filtered by the query prefix (case-insensitive); entries can be removed one by one or cleared. */
    @Test
    fun ac21HistoryFilteringRemoveAndClear() = runTest {
        history.entries.value = listOf("Kotlin", "kodein", "java")
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(listOf("Kotlin", "kodein", "java"), vm.state.value.history)
        vm.type("ko")
        advanceUntilIdle()
        assertEquals(listOf("Kotlin", "kodein"), vm.state.value.history)
        vm.removeFromHistory("kodein")
        advanceUntilIdle()
        assertEquals(listOf("Kotlin"), vm.state.value.history)
        vm.clearHistory()
        advanceUntilIdle()
        assertEquals(emptyList(), vm.state.value.history)
        assertFalse(vm.state.value.toString().contains("ko"), "AC-22: state toString hides the query")
    }
}
