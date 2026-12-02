@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.playlist

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.ui.component.ChannelTarget
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PlaylistPage
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.data.youtube.testing.videoDetailsOf
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** video-card-menu AC-7, AC-19: PlaylistViewModel's "Go to channel" lookup wiring (§3.3). */
class PlaylistChannelMenuViewModelTest {
    private val source = FakeYouTubeSource()
    private val owner = PlaylistFixtures.playlist.owner?.id
    private val other = ChannelId("UC" + "k".repeat(22))
    private val idless = PlaylistFixtures.videos(0..19).map { it.copy(channel = ChannelRef(null, "Private Channel")) }

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel(): PlaylistViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        source.playlistResult =
            AppResult.Success(PlaylistPage(PlaylistFixtures.playlist, null, Page(idless, next = null)))
        return PlaylistViewModel(PlaylistFixtures.playlist.id, source)
    }

    private fun lookups() = source.calls.count { it.startsWith("videoDetails") }

    @Test
    fun ac7LookupOnlyAfterPrepareOpensTheVideosChannel() = runTest {
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(20, vm.state.value.items.items.size)
        assertEquals(0, lookups())
        source.videoDetailsResult = AppResult.Success(videoDetailsOf(idless[3].copy(channel = ChannelRef(other, "x"))))
        vm.prepareChannel(idless[3])
        vm.openChannel(idless[3])
        advanceUntilIdle()
        assertEquals(1, lookups())
        assertEquals(other, vm.state.value.channelToOpen, "the video's channel, not the owner $owner")
        assertEquals(ChannelTarget.Resolved(idless[3].id, other), vm.state.value.channelTarget)
        val text = vm.state.value.toString()
        listOf(idless[3].id.value, other.value, idless[3].title, PlaylistFixtures.playlist.title).forEach {
            assertFalse(text.contains(it), "AC-19 leaked: $it")
        }
    }
}
