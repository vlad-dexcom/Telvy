package tv.telvy.feature.home

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogSink
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.youtube.api.TrendingCategory
import tv.telvy.data.youtube.api.TrendingCategory.Gaming
import tv.telvy.data.youtube.api.TrendingCategory.Live
import tv.telvy.data.youtube.api.TrendingCategory.MoviesAndTrailers
import tv.telvy.data.youtube.api.TrendingCategory.Music
import tv.telvy.data.youtube.api.TrendingCategory.Podcasts
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {
    private val source = TrendingSource().apply {
        TrendingCategory.entries.forEachIndexed { i, category -> first[category] = page(1..5, "c$i", next = "n$i") }
    }

    // Failures are logged; a recording sink keeps platform loggers (android.util.Log on host tests) out.
    private val logs = RecordingLogSink()
    private var previousSink: LogSink = Log.sink

    @BeforeTest
    fun installSink() {
        previousSink = Log.sink
        Log.sink = logs
    }

    // AC-14: the public tests run as a guest; the personal API is never called.
    private val guest = TestAuthRepository()
    private val youtube = FakeAuthenticatedYouTube()

    @AfterTest
    fun tearDown() {
        Log.sink = previousSink
        Dispatchers.resetMain()
        assertEquals(emptyList(), youtube.calls, "AC-14: a guest never calls AuthenticatedYouTube")
    }

    private fun TestScope.viewModel(): HomeViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return HomeViewModel(source, auth = { guest }, youtube = { youtube }, fallbackQuery = queries::get)
    }

    private fun HomeViewModel.section(category: TrendingCategory) =
        state.value.sections.single { it.category == category }.items

    private val queries =
        mapOf(Music to "qMusic", Gaming to "qGaming", MoviesAndTrailers to "qMovies", Podcasts to "qPod")

    private fun HomeViewModel.categories() = state.value.sections.map { it.category }

    /** AC-14: Live and Music load on creation, the others only on loadMore; all five in the §7 decision 2 order. */
    @Test
    fun ac14LoadsLiveAndMusicEagerlyAndTheRestLazily() = runTest {
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(listOf("Live:first", "Music:first"), source.trendingCalls)
        assertEquals(listOf(Live, Music, Gaming, MoviesAndTrailers, Podcasts), vm.categories())
        assertEquals(5, vm.section(Live).items.size)
        assertEquals(0, vm.section(Gaming).items.size)

        vm.loadMore(Gaming)
        advanceUntilIdle()
        assertEquals(listOf("Live:first", "Music:first", "Gaming:first"), source.trendingCalls)
        assertEquals(5, vm.section(Gaming).items.size)
    }

    /** AC-14: each section pages independently through trending(category, page). */
    @Test
    fun ac14SectionsPageIndependently() = runTest {
        source.more[Live] = page(6..8, "c0")
        val vm = viewModel()
        advanceUntilIdle()
        vm.loadMore(Live)
        advanceUntilIdle()
        assertEquals(listOf("Live:first", "Music:first", "Live:more"), source.trendingCalls)
        assertEquals(8, vm.section(Live).items.size)
        assertEquals(true, vm.section(Live).endReached)
        assertEquals(5, vm.section(Music).items.size)
    }

    /** AC-14: one failing section has an error and Retry; the others are unaffected. */
    @Test
    fun ac14FailingSectionIsIsolatedAndRetries() = runTest {
        source.first[Music] = AppResult.Failure(AppError.Network("offline"))
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(AppError.Network("offline"), vm.section(Music).error)
        assertNull(vm.section(Live).error)
        assertEquals(5, vm.section(Live).items.size)

        source.first[Music] = page(1..2, "m")
        vm.retry(Music)
        advanceUntilIdle()
        assertNull(vm.section(Music).error)
        assertEquals(2, vm.section(Music).items.size)
    }

    /** AC-14: refresh reloads every loaded section, and only those. */
    @Test
    fun ac14RefreshReloadsLoadedSections() = runTest {
        val vm = viewModel()
        advanceUntilIdle()
        vm.loadMore(Podcasts)
        advanceUntilIdle()
        source.trendingCalls.clear()
        vm.refresh()
        advanceUntilIdle()
        assertEquals(setOf("Live:first", "Music:first", "Podcasts:first"), source.trendingCalls.toSet())
        assertEquals(3, source.trendingCalls.size)
    }

    /**
     * AC-14a: a category whose first page is empty, unparsable or unavailable is hidden (NewPipe v0.27.1 returns
     * nothing for two charts and cannot parse a third); Live and Music stay first. Transient errors keep the row.
     */
    @Test
    fun ac14aHidesEmptyAndBrokenCategories() = runTest {
        source.first[Music] = page(IntRange.EMPTY)
        source.first[Gaming] = AppResult.Failure(AppError.Http(503, "unavailable"))
        source.first[MoviesAndTrailers] = page(IntRange.EMPTY)
        source.first[Podcasts] = AppResult.Failure(AppError.Parsing("cannot parse"))
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(listOf(Live, Gaming, MoviesAndTrailers, Podcasts), vm.categories())

        TrendingCategory.entries.forEach(vm::loadMore)
        advanceUntilIdle()
        assertEquals(listOf(Live, Gaming), vm.categories())
        assertEquals(AppError.Http(503, "unavailable"), vm.section(Gaming).error)

        // Unavailable content cannot be retried either.
        source.first[Live] = AppResult.Failure(AppError.Unavailable(UnavailableReason.GeoRestricted, "geo"))
        vm.refresh()
        advanceUntilIdle()
        assertEquals(listOf(Gaming), vm.categories())
    }

    /** AC-14a: hidden categories are not requested again by loadMore, but refresh re-checks them. */
    @Test
    fun ac14aRefreshBringsBackARecoveredCategory() = runTest {
        source.first[Music] = page(IntRange.EMPTY)
        val vm = viewModel()
        advanceUntilIdle()
        vm.loadMore(Music)
        advanceUntilIdle()
        assertEquals(listOf("Live:first", "Music:first"), source.trendingCalls)

        source.first[Music] = page(1..3, "m")
        vm.refresh()
        advanceUntilIdle()
        assertEquals(listOf(Live, Music, Gaming, MoviesAndTrailers, Podcasts), vm.categories())
        assertEquals(3, vm.section(Music).items.size)
    }

    /**
     * AC-14b: an empty chart is replaced by the category's search (Videos filter) in the same row and position; only
     * videos are kept, and further pages come from the search continuation, not the chart.
     */
    @Test
    fun ac14bEmptyChartFallsBackToSearch() = runTest {
        source.first[Music] = page(IntRange.EMPTY)
        source.searchFirst["qMusic"] = searchPage(1..4, "s", next = "sn")
        source.searchMore["qMusic"] = searchPage(5..6, "s")
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(listOf(Live, Music, Gaming, MoviesAndTrailers, Podcasts), vm.categories())
        assertEquals((1..4).map { video(it, "s") }, vm.section(Music).items)
        assertEquals(listOf("qMusic:Videos:first"), source.searchCalls)

        vm.loadMore(Music)
        advanceUntilIdle()
        assertEquals(listOf("qMusic:Videos:first", "qMusic:Videos:more"), source.searchCalls)
        assertEquals(listOf("Live:first", "Music:first"), source.trendingCalls)
        assertEquals(6, vm.section(Music).items.size)
    }

    /**
     * AC-14b: a category is hidden only when its fallback would hide it too; a transient fallback error keeps the row,
     * and Retry checks the chart first. Live has no fallback; a transient chart error does not fall back.
     */
    @Test
    fun ac14bHidesOnlyWhenTheFallbackFailsToo() = runTest {
        source.first[Live] = AppResult.Failure(AppError.Parsing("cannot parse"))
        source.first[Music] = page(IntRange.EMPTY)
        source.first[Gaming] = AppResult.Failure(AppError.Network("offline"))
        source.first[MoviesAndTrailers] = page(IntRange.EMPTY)
        source.searchFirst["qMovies"] = AppResult.Failure(AppError.Network("offline"))
        source.first[Podcasts] = AppResult.Failure(AppError.Parsing("Could not get channel name"))
        source.searchFirst["qPod"] = AppResult.Failure(AppError.Parsing("cannot parse"))
        val vm = viewModel()
        advanceUntilIdle()
        listOf(Gaming, MoviesAndTrailers, Podcasts).forEach(vm::loadMore)
        advanceUntilIdle()
        // Music falls back to an empty search (hidden); Live has no fallback query.
        assertEquals(listOf(Gaming, MoviesAndTrailers), vm.categories())
        val searches = setOf("qMusic:Videos:first", "qMovies:Videos:first", "qPod:Videos:first")
        assertEquals(searches, source.searchCalls.toSet())
        assertEquals(AppError.Network("offline"), vm.section(Gaming).error)
        assertEquals(AppError.Network("offline"), vm.section(MoviesAndTrailers).error)

        source.first[MoviesAndTrailers] = page(1..2, "t")
        source.trendingCalls.clear()
        vm.retry(MoviesAndTrailers)
        advanceUntilIdle()
        assertEquals(listOf("MoviesAndTrailers:first"), source.trendingCalls)
        assertEquals(listOf(video(1, "t"), video(2, "t")), vm.section(MoviesAndTrailers).items)
    }

    /** AC-14b: refresh checks the chart again; a chart that YouTube fills again replaces the search row. */
    @Test
    fun ac14bRefreshPrefersARecoveredChart() = runTest {
        source.first[Music] = page(IntRange.EMPTY)
        source.searchFirst["qMusic"] = searchPage(1..4, "s", next = "sn")
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(4, vm.section(Music).items.size)

        source.first[Music] = page(1..3, "m", next = "mn")
        source.more[Music] = page(4..5, "m")
        vm.refresh()
        advanceUntilIdle()
        assertEquals((1..3).map { video(it, "m") }, vm.section(Music).items)
        vm.loadMore(Music)
        advanceUntilIdle()
        assertEquals(5, vm.section(Music).items.size)
        assertEquals(listOf("qMusic:Videos:first"), source.searchCalls)
    }
}
