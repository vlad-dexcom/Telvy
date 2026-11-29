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

    @AfterTest
    fun tearDown() {
        Log.sink = previousSink
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModel(): HomeViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return HomeViewModel(source)
    }

    private fun HomeViewModel.section(category: TrendingCategory) =
        state.value.sections.single { it.category == category }.items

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
}
