@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.playlist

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
import tv.telvy.core.ui.LoadState
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaylistViewModelTest {
    private val source = FakeYouTubeSource()
    private val id = PlaylistFixtures.playlist.id

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel(): PlaylistViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return PlaylistViewModel(id, source).also { runCurrent() }
    }

    /** AC-45: header and first page come from `playlist(id)`, then `playlistItems` until `next == null`. */
    @Test
    fun ac45HeaderFirstPageThenItemsUntilEnd() = runTest {
        source.playlistResult = AppResult.Success(PlaylistFixtures.page(0..2, next = PageToken("p2")))
        val vm = viewModel()
        val header = assertIs<LoadState.Loaded<PlaylistHeader>>(vm.state.value.header).value
        assertEquals(PlaylistHeader(PlaylistFixtures.playlist, "About"), header)
        assertEquals(PlaylistFixtures.videos(0..2), vm.state.value.items.items)
        assertFalse(vm.state.value.items.endReached)

        source.playlistItemsResult = AppResult.Success(Page(PlaylistFixtures.videos(3..4), next = PageToken("p3")))
        vm.loadMore()
        runCurrent()
        source.playlistItemsResult = AppResult.Success(Page(PlaylistFixtures.videos(5..5), next = null))
        vm.loadMore()
        runCurrent()
        assertEquals(PlaylistFixtures.videos(0..5), vm.state.value.items.items)
        assertTrue(vm.state.value.items.endReached)
        vm.loadMore()
        runCurrent()
        assertEquals(listOf("playlist($id)", "playlistItems($id)", "playlistItems($id)"), source.calls)
    }

    /** AC-45 (as AC-43): a header failure gives Failed with Retry, which reloads `playlist(id)`. */
    @Test
    fun ac45HeaderFailureAndRetry() = runTest {
        source.playlistResult = AppResult.Failure(AppError.Network("offline"))
        val vm = viewModel()
        assertIs<AppError.Network>(assertIs<LoadState.Failed>(vm.state.value.header).error)
        source.playlistResult = AppResult.Success(PlaylistFixtures.page(0..1, next = null))
        vm.retry()
        assertEquals(LoadState.Loading, vm.state.value.header)
        runCurrent()
        assertIs<LoadState.Loaded<*>>(vm.state.value.header)
        assertEquals(PlaylistFixtures.videos(0..1), vm.state.value.items.items)
        assertEquals(listOf("playlist($id)", "playlist($id)"), source.calls)
    }

    /** AC-45 (as AC-43): a page failure keeps the header and loaded items; Retry repeats only that page. */
    @Test
    fun ac45PageFailureIsIsolatedWithRetry() = runTest {
        source.playlistResult = AppResult.Success(PlaylistFixtures.page(0..2, next = PageToken("p2")))
        val vm = viewModel()
        source.playlistItemsResult = AppResult.Failure(AppError.Http(500, "server"))
        vm.loadMore()
        runCurrent()
        assertIs<LoadState.Loaded<*>>(vm.state.value.header)
        assertIs<AppError.Http>(vm.state.value.items.error)
        assertEquals(3, vm.state.value.items.items.size)
        source.playlistItemsResult = AppResult.Success(Page(PlaylistFixtures.videos(3..3), next = null))
        vm.retry()
        runCurrent()
        assertNull(vm.state.value.items.error)
        assertEquals(PlaylistFixtures.videos(0..3), vm.state.value.items.items)
        assertEquals(listOf("playlist($id)", "playlistItems($id)", "playlistItems($id)"), source.calls)
    }
}
