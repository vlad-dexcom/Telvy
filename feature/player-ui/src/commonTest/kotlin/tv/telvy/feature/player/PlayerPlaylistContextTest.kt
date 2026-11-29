@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Video
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.testing.Fixtures
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** features-public AC-47: "next" in playlist context (PlaylistCursor). */
class PlayerPlaylistContextTest {
    private val playlistId = PlaylistId("PLcontext")
    private val current: Video = PlayerTestData.video

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun test(block: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        block()
    }

    private fun harness(
        pages: List<List<Video>>,
        id: PlaylistId = playlistId,
    ): Pair<PlayerHarness, PagedPlaylistSource> {
        val fake = PlayerTestData.source()
        val source = PagedPlaylistSource(fake, Fixtures.playlist.copy(id = id), pages)
        return PlayerHarness(source = fake, playlistId = id, youtube = source) to source
    }

    /** AC-47: up next is the next playlist item (not related), and autoplay keeps the playlist context. */
    @Test
    fun ac47UpNextIsNextPlaylistItem() = test {
        val (h, source) = harness(listOf(listOf(playlistVideo(0), current, playlistVideo(2))))
        val routes = mutableListOf<PlayerRoute>()
        backgroundScope.launch { h.viewModel.navigateTo.collect { routes += it } }
        assertTrue(h.viewModel.state.value.hasNext)
        h.controller.becomeReady()
        h.controller.finish()
        assertEquals(UpNext(playlistVideo(2), 5.seconds), h.viewModel.state.value.upNext)
        advanceTimeBy(5.seconds)
        runCurrent()
        assertEquals(listOf(PlayerRoute(playlistVideo(2).id.value, playlistId = "PLcontext")), routes)
        assertFalse(h.source.calls.any { it.startsWith("related(") }, "related is not used in playlist context")
        assertTrue(source.requestedTokens.isEmpty())
    }

    /** AC-47: the current video ends a page → the next item is the first of the following page. */
    @Test
    fun ac47NextAcrossPageBoundary() = test {
        val (h, source) = harness(
            listOf(
                listOf(playlistVideo(0), playlistVideo(1)),
                listOf(playlistVideo(2), current),
                listOf(playlistVideo(4), playlistVideo(5)),
            ),
        )
        val routes = mutableListOf<PlayerRoute>()
        backgroundScope.launch { h.viewModel.navigateTo.collect { routes += it } }
        runCurrent()
        assertEquals(listOf("p1", "p2"), source.requestedTokens)
        h.viewModel.playUpNext()
        runCurrent()
        assertEquals(listOf(PlayerRoute(playlistVideo(4).id.value, playlistId = "PLcontext")), routes)
    }

    /** AC-47: the last item of the playlist has no up next (no fallback to related). */
    @Test
    fun ac47LastItemHasNoUpNext() = test {
        val (h, _) = harness(listOf(listOf(playlistVideo(0)), listOf(playlistVideo(1), current)))
        assertFalse(h.viewModel.state.value.hasNext)
        h.controller.becomeReady()
        h.controller.finish()
        assertNull(h.viewModel.state.value.upNext)
        assertFalse(h.source.calls.any { it.startsWith("related(") })
    }

    /** AC-47: a mix (`RD…`) playlist works the same way. */
    @Test
    fun ac47MixPlaylist() = test {
        val mix = PlaylistId("RD${current.id.value}")
        val (h, _) = harness(listOf(listOf(current, playlistVideo(1), playlistVideo(2))), id = mix)
        h.controller.becomeReady()
        h.controller.finish()
        assertEquals(playlistVideo(1), h.viewModel.state.value.upNext?.video)
    }

    /** AC-47: a failing playlist request gives no up next (and no related fallback). */
    @Test
    fun ac47PlaylistFailureGivesNoUpNext() = test {
        val fake = PlayerTestData.source().apply { playlistResult = AppResult.Failure(AppError.Network("offline")) }
        val h = PlayerHarness(source = fake, playlistId = playlistId)
        assertFalse(h.viewModel.state.value.hasNext)
        assertFalse(fake.calls.any { it.startsWith("related(") })
    }

    /** AC-47 / AC-36: without a playlistId the first related video is used. */
    @Test
    fun ac47WithoutPlaylistUsesRelated() = test {
        val h = PlayerHarness()
        h.controller.becomeReady()
        h.controller.finish()
        assertEquals(PlayerTestData.next, h.viewModel.state.value.upNext?.video)
        assertFalse(h.source.calls.any { it.startsWith("playlist") })
    }

    /** PlaylistCursor stops after MaxPages pages when the current video is not found. */
    @Test
    fun ac47CursorStopsAfterMaxPages() = test {
        val pages = List(PlaylistCursor.MaxPages + 5) { listOf(playlistVideo(it)) }
        val source = PagedPlaylistSource(PlayerTestData.source(), Fixtures.playlist, pages)
        assertNull(PlaylistCursor(source, playlistId).nextAfter(current.id))
        assertEquals(PlaylistCursor.MaxPages - 1, source.requestedTokens.size)
    }
}
