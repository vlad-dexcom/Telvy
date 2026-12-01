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
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.ui.component.ChannelTarget
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.TrendingCategory.Live
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.data.youtube.testing.videoDetailsOf
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

/** video-card-menu AC-7, AC-19: HomeViewModel's "Go to channel" lookup wiring (§3.3). */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeChannelMenuViewModelTest {
    private val channel = ChannelId("UC" + "k".repeat(22))
    private val fake = FakeYouTubeSource()
    private val idless = (1..20).map { video(it, "n").copy(channel = ChannelRef(null, "Private Channel")) }
    private val source = TrendingSource(fake).apply {
        first[Live] = AppResult.Success(Page(idless, null))
    }
    private val auth = TestAuthRepository(accounts = listOf(accountA, accountB), active = null)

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

    private fun TestScope.viewModel(): HomeViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return HomeViewModel(
            source,
            auth = { auth },
            youtube = { FakeAuthenticatedYouTube() },
            fallbackQuery = { null },
        )
    }

    private fun lookups() = fake.calls.count { it.startsWith("videoDetails") }

    private fun resolvesTo(video: Video, id: ChannelId?) {
        fake.videoDetailsResult = AppResult.Success(videoDetailsOf(video.copy(channel = ChannelRef(id, "x"))))
    }

    @Test
    fun ac7LookupOnlyForIdLessVideosAfterPrepare() = runTest {
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(20, vm.state.value.sections.single { it.category == Live }.items.items.size)
        assertEquals(0, lookups(), "rendering ID-less cards requests nothing")

        // Known ID: no request, opens directly.
        val known = video(1, "k")
        vm.prepareChannel(known)
        vm.openChannel(known)
        advanceUntilIdle()
        assertEquals(0, lookups())
        assertEquals(known.channel.id, vm.state.value.channelToOpen)
        vm.channelOpened()
        advanceUntilIdle()
        assertNull(vm.state.value.channelToOpen)

        resolvesTo(idless[0], channel)
        vm.prepareChannel(idless[0])
        advanceUntilIdle()
        assertEquals(1, lookups())
        assertEquals(ChannelTarget.Resolved(idless[0].id, channel), vm.state.value.channelTarget)
        assertNull(vm.state.value.channelToOpen)
        vm.openChannel(idless[0])
        advanceUntilIdle()
        assertEquals(1, lookups())
        assertEquals(channel, vm.state.value.channelToOpen)
        vm.channelOpened()
        vm.closeChannel()
        advanceUntilIdle()
        assertNull(vm.state.value.channelTarget)
    }

    @Test
    fun ac7IdentitySwitchClearsLookupAndCache() = runTest {
        val vm = viewModel()
        advanceUntilIdle()
        resolvesTo(idless[0], channel)
        vm.prepareChannel(idless[0])
        advanceUntilIdle()
        assertIs<ChannelTarget.Resolved>(vm.state.value.channelTarget)
        auth.activeAccount.value = accountA
        advanceUntilIdle()
        assertNull(vm.state.value.channelTarget)
        vm.prepareChannel(idless[0])
        advanceUntilIdle()
        assertEquals(2, lookups(), "the cache was cleared")
    }

    @Test
    fun ac19NoIdsOrTitlesInStateOrLogs() = runTest {
        val vm = viewModel()
        advanceUntilIdle()
        fake.videoDetailsResult = AppResult.Failure(AppError.Network("failed ${idless[1].id.value}"))
        vm.openChannel(idless[1])
        advanceUntilIdle()
        val failed = assertIs<ChannelTarget.Failed>(vm.state.value.channelTarget)
        resolvesTo(idless[2], channel)
        vm.openChannel(idless[2])
        advanceUntilIdle()
        val text = vm.state.value.toString() + failed + logs.entries.joinToString { it.message }
        listOf(idless[1].id.value, idless[2].id.value, channel.value, idless[1].title, "Private Channel").forEach {
            assertFalse(text.contains(it), "leaked: $it")
        }
    }
}
