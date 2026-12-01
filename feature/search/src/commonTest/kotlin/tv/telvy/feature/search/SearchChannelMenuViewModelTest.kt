package tv.telvy.feature.search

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
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.ui.component.ChannelTarget
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.data.youtube.testing.videoDetailsOf
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** video-card-menu AC-7, AC-19: SearchViewModel's "Go to channel" lookup wiring (§3.3). */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchChannelMenuViewModelTest {
    private val channel = ChannelId("UC" + "k".repeat(22))
    private val idless: List<Video> = (1..20).map {
        (videoItem(it) as ContentItem.VideoItem).video.copy(channel = ChannelRef(null, "Private Channel"))
    }
    private val source = FakeYouTubeSource().apply {
        searchResult = searchResult(items = idless.map { ContentItem.VideoItem(it) })
    }
    private val logs = RecordingLogSink()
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
    }

    private fun TestScope.viewModel(): SearchViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return SearchViewModel(source, InMemoryHistory(), InMemorySettings())
    }

    private fun lookups() = source.calls.count { it.startsWith("videoDetails") }

    @Test
    fun ac7LookupOnlyAfterPrepareAndNewSearchIsNewContainer() = runTest {
        val vm = viewModel()
        vm.submit("private query")
        advanceUntilIdle()
        assertEquals(20, vm.state.value.results?.items?.size)
        assertEquals(0, lookups(), "rendering ID-less results requests nothing")
        val generation = vm.state.value.generation

        val known = (videoItem(99) as ContentItem.VideoItem).video
        vm.openChannel(known)
        advanceUntilIdle()
        assertEquals(0, lookups())
        assertEquals(known.channel.id, vm.state.value.channelToOpen)
        vm.channelOpened()

        val resolved = idless[0].copy(channel = ChannelRef(channel, "x"))
        source.videoDetailsResult = AppResult.Success(videoDetailsOf(resolved))
        vm.prepareChannel(idless[0])
        advanceUntilIdle()
        assertEquals(1, lookups())
        assertEquals(ChannelTarget.Resolved(idless[0].id, channel), vm.state.value.channelTarget)
        vm.openChannel(idless[0])
        advanceUntilIdle()
        assertEquals(channel, vm.state.value.channelToOpen)

        vm.setFilter(SearchFilter.Videos)
        advanceUntilIdle()
        assertNotEquals(generation, vm.state.value.generation, "a new filter is a new menu container")
    }

    @Test
    fun ac19NoIdsOrTitlesInStateOrLogs() = runTest {
        val vm = viewModel()
        vm.submit("private query")
        advanceUntilIdle()
        source.videoDetailsResult = AppResult.Failure(AppError.Network("failed ${idless[1].id.value}"))
        vm.openChannel(idless[1])
        advanceUntilIdle()
        assertIs<ChannelTarget.Failed>(vm.state.value.channelTarget)
        vm.closeChannel()
        advanceUntilIdle()
        assertNull(vm.state.value.channelTarget)
        vm.openChannel(idless[1])
        advanceUntilIdle()
        val text = vm.state.value.toString() + vm.state.value.channelTarget + logs.entries.joinToString { it.message }
        listOf(idless[1].id.value, idless[1].title, "Private Channel").forEach {
            assertFalse(text.contains(it), "leaked: $it")
        }
    }
}
