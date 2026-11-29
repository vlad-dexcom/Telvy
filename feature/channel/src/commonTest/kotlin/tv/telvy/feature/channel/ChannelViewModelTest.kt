@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.channel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.testing.Fixtures
import tv.telvy.core.ui.LoadState
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChannelViewModelTest {
    private val source = FakeYouTubeSource()
    private val id = Fixtures.channel.id

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel(): ChannelViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return ChannelViewModel(id, source).also { runCurrent() }
    }

    /** AC-43: the header loads and the first tab is selected and loaded; other tabs are not requested. */
    @Test
    fun ac43HeaderLoadsAndFirstTabIsSelected() = runTest {
        source.channelResult = AppResult.Success(ChannelFixtures.details())
        source.channelTabResult = AppResult.Success(Page(ChannelFixtures.videos(0..2), next = null))
        val vm = viewModel()
        val state = vm.state.value
        assertEquals(ChannelFixtures.details(), assertIs<LoadState.Loaded<*>>(state.header).value)
        assertEquals(ChannelTab.Videos, state.selectedTab)
        assertEquals(setOf(ChannelTab.Videos), state.tabs.keys)
        assertEquals(3, state.tabs.getValue(ChannelTab.Videos).items.size)
        assertEquals(listOf("channel($id)", "channelTab($id, Videos, false)"), source.calls)
    }

    /** AC-43: a tab loads lazily on its first selection only, and pages with `next`. */
    @Test
    fun ac43TabLoadsLazilyAndPages() = runTest {
        source.channelResult = AppResult.Success(ChannelFixtures.details())
        source.channelTabResult = AppResult.Success(Page(ChannelFixtures.videos(0..2), next = PageToken("p2")))
        val vm = viewModel()
        vm.selectTab(ChannelTab.Shorts)
        runCurrent()
        assertEquals(ChannelTab.Shorts, vm.state.value.selectedTab)
        source.channelTabResult = AppResult.Success(Page(ChannelFixtures.videos(3..4), next = null))
        vm.loadMore()
        runCurrent()
        val shorts = vm.state.value.tabs.getValue(ChannelTab.Shorts)
        assertEquals(5, shorts.items.size)
        assertTrue(shorts.endReached)
        // Back to Videos: no new first-page request, its items are kept.
        vm.selectTab(ChannelTab.Videos)
        runCurrent()
        assertEquals(3, vm.state.value.tabs.getValue(ChannelTab.Videos).items.size)
        assertEquals(
            listOf(
                "channel($id)",
                "channelTab($id, Videos, false)",
                "channelTab($id, Shorts, false)",
                "channelTab($id, Shorts, true)",
            ),
            source.calls,
        )
        // A tab the channel does not have is ignored.
        vm.selectTab(ChannelTab.Live)
        assertEquals(ChannelTab.Videos, vm.state.value.selectedTab)
    }

    /** AC-43: a tab failure is isolated (other tabs keep their items) and Retry repeats only that tab. */
    @Test
    fun ac43TabFailureIsIsolatedWithRetry() = runTest {
        source.channelResult = AppResult.Success(ChannelFixtures.details())
        source.channelTabResult = AppResult.Success(Page(ChannelFixtures.videos(0..2), next = null))
        val vm = viewModel()
        source.channelTabResult = AppResult.Failure(AppError.Network("offline"))
        vm.selectTab(ChannelTab.Playlists)
        runCurrent()
        val state = vm.state.value
        assertIs<LoadState.Loaded<*>>(state.header)
        assertIs<AppError.Network>(state.tabs.getValue(ChannelTab.Playlists).error)
        assertNull(state.tabs.getValue(ChannelTab.Videos).error)
        assertEquals(3, state.tabs.getValue(ChannelTab.Videos).items.size)
        source.channelTabResult = AppResult.Success(Page(listOf(ChannelFixtures.playlistItem), next = null))
        vm.retry()
        runCurrent()
        val playlists = vm.state.value.tabs.getValue(ChannelTab.Playlists)
        assertNull(playlists.error)
        assertEquals(listOf(ChannelFixtures.playlistItem), playlists.items)
        assertEquals("channelTab($id, Playlists, false)", source.calls.last())
        assertEquals(1, source.calls.count { it == "channel($id)" })
    }

    /** AC-43: a header failure gives Failed (ErrorState), no tab request, and Retry reloads the header. */
    @Test
    fun ac43HeaderFailureAndRetry() = runTest {
        source.channelResult = AppResult.Failure(AppError.Network("offline"))
        val vm = viewModel()
        assertIs<AppError.Network>(assertIs<LoadState.Failed>(vm.state.value.header).error)
        assertNull(vm.state.value.selectedTab)
        assertEquals(listOf("channel($id)"), source.calls)
        source.channelResult = AppResult.Success(ChannelFixtures.details())
        source.channelTabResult = AppResult.Success(Page(ChannelFixtures.videos(0..1), next = null))
        vm.retry()
        runCurrent()
        assertIs<LoadState.Loaded<*>>(vm.state.value.header)
        assertEquals(ChannelTab.Videos, vm.state.value.selectedTab)
    }

    /** AC-43: a channel without tabs has no selected tab and makes no tab request. */
    @Test
    fun ac43ChannelWithoutTabs() = runTest {
        source.channelResult = AppResult.Success(ChannelFixtures.details(tabs = emptyList()))
        val vm = viewModel()
        assertNull(vm.state.value.selectedTab)
        assertEquals(listOf("channel($id)"), source.calls)
    }

    /** AC-43: items repeated by a continuation are de-duplicated. */
    @Test
    fun ac43DeduplicatesAcrossPages() = runTest {
        source.channelResult = AppResult.Success(ChannelFixtures.details())
        source.channelTabResult = AppResult.Success(Page(ChannelFixtures.videos(0..2), next = PageToken("p2")))
        val vm = viewModel()
        source.channelTabResult = AppResult.Success(Page(ChannelFixtures.videos(2..3), next = null))
        vm.loadMore()
        runCurrent()
        val items = vm.state.value.tabs.getValue(ChannelTab.Videos).items
        assertEquals(ChannelFixtures.videos(0..3), items)
        assertTrue(items.all { it is ContentItem.VideoItem })
    }
}
