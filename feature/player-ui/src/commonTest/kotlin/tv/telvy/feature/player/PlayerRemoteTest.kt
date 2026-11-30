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
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.data.remote.api.RemotePlayState
import tv.telvy.data.remote.api.RemoteQueue
import tv.telvy.data.remote.testing.FakeRemotePlaybackHub
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** remote-control §3.7: the player's remote target and the remote queue (AC-44…AC-49). */
class PlayerRemoteTest {
    private val a = PlayerTestData.videoId
    private val b = VideoId("bbbbbbbbbbb")
    private val c = VideoId("ccccccccccc")

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun test(block: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        block()
    }

    private fun PlayerHarness.target() = assertNotNull((remote as FakeRemotePlaybackHub).target.value)

    /** AC-44 (player part), AC-45: commands map to the controller; volume is the player's and never persisted. */
    @Test
    fun remoteControlAc44TargetCommandsReachTheController() = test {
        val hub = FakeRemotePlaybackHub()
        val h = PlayerHarness(remote = hub)
        h.controller.becomeReady()
        h.viewModel.setRemoteTargetActive(true)
        val before = h.controller.commands.size
        h.target().pause()
        h.target().play()
        h.target().seekTo(30.seconds)
        h.target().setVolume(0.4f)
        h.target().setVolume(0f)
        h.target().stop()
        assertEquals(
            listOf("pause", "play", "seekTo(30s, User)", "setVolume(0.4)", "setVolume(0.0)", "stop"),
            h.controller.commands.drop(before),
        )
        assertEquals(0, h.settings.writes)
        h.clear()
    }

    /** AC-47: the status mirrors PlayerState/PlaybackProgress. */
    @Test
    fun remoteControlAc47StatusMirrorsThePlayer() = test {
        val hub = FakeRemotePlaybackHub()
        val h = PlayerHarness(remote = hub)
        h.viewModel.setRemoteTargetActive(true)
        val status = h.target().status
        assertEquals(RemotePlayState.Unstarted, status.value.state)
        h.controller.becomeReady()
        h.controller.advanceTo(12.seconds)
        assertEquals(RemotePlayState.Playing, status.value.state)
        assertEquals(a, status.value.videoId)
        assertEquals(12.seconds, status.value.position)
        assertEquals(h.controller.progress.value.duration, status.value.duration)
        assertEquals(12.seconds, status.value.buffered)
        assertEquals(100 to false, status.value.volume to status.value.muted)
        h.controller.pause()
        assertEquals(RemotePlayState.Paused, status.value.state)
        h.controller.emitBuffering()
        assertEquals(RemotePlayState.Buffering, status.value.state)
        h.controller.setVolume(0.4f)
        assertEquals(40 to false, status.value.volume to status.value.muted)
        h.controller.setVolume(0f)
        assertTrue(status.value.muted)
        h.controller.becomeReady()
        h.controller.finish()
        assertEquals(RemotePlayState.Ended, status.value.state)
        h.controller.stop()
        assertEquals(RemotePlayState.Idle, status.value.state)
        h.clear()
    }

    /** AC-48: registered only while active, closed in onCleared; the newest registration wins. */
    @Test
    fun remoteControlAc48RegistrationFollowsTheRouteAndClear() = test {
        val hub = FakeRemotePlaybackHub()
        val first = PlayerHarness(remote = hub)
        assertNull(hub.target.value)
        first.viewModel.setRemoteTargetActive(true)
        val firstTarget = first.target()
        first.viewModel.setRemoteTargetActive(false)
        assertNull(hub.target.value)
        first.viewModel.setRemoteTargetActive(true)
        val second = PlayerHarness(remote = hub)
        second.viewModel.setRemoteTargetActive(true)
        val secondTarget = second.target()
        assertFalse(firstTarget === secondTarget)
        // The older one closing does not unregister the newer one.
        first.clear()
        assertSame(secondTarget, hub.target.value)
        second.clear()
        assertNull(hub.target.value)
        // Without a hub (phones) nothing happens.
        PlayerHarness().viewModel.setRemoteTargetActive(true)
    }

    /** AC-46: a remote-queue route follows the queue, never related videos, and ends at the last item. */
    @Test
    fun remoteControlAc46RemoteQueueAutoplayEndsAtTheLastItem() = test {
        val hub = FakeRemotePlaybackHub()
        hub.queue.value = RemoteQueue.of(listOf(a, b), 0, null)
        val h = PlayerHarness(remote = hub, remoteQueue = true)
        val routes = mutableListOf<PlayerRoute>()
        backgroundScope.launch { h.viewModel.navigateTo.collect { routes += it } }
        runCurrent()
        assertTrue(h.viewModel.state.value.hasNext)
        h.controller.becomeReady()
        h.controller.finish()
        runCurrent()
        assertEquals(listOf(PlayerRoute(b.value, remoteQueue = true)), routes)
        assertEquals(listOf(b), hub.moves)
        assertNull(h.viewModel.state.value.upNext)
        assertFalse(h.source.calls.any { it.startsWith("related(") })
        h.clear()
        // The last item: playback ends; no related video, no navigation.
        val last = PlayerHarness(remote = hub, remoteQueue = true, videoId = b)
        val lastRoutes = mutableListOf<PlayerRoute>()
        backgroundScope.launch { last.viewModel.navigateTo.collect { lastRoutes += it } }
        runCurrent()
        assertFalse(last.viewModel.state.value.hasNext)
        last.controller.becomeReady()
        last.controller.finish()
        advanceTimeBy(10.seconds)
        runCurrent()
        assertTrue(lastRoutes.isEmpty())
        assertNull(last.viewModel.state.value.upNext)
        // An updated queue (UpdateQueue) gives the current item a next one again.
        hub.queue.value = RemoteQueue.of(listOf(a, b, c), 1, null)
        runCurrent()
        assertTrue(last.viewModel.state.value.hasNext)
        last.clear()
    }

    /** AC-49: local and remote commands run in the order they were issued, none lost. */
    @Test
    fun remoteControlAc49LocalInputAndRemoteCommandsKeepTheirOrder() = test {
        val hub = FakeRemotePlaybackHub()
        val h = PlayerHarness(remote = hub)
        h.controller.becomeReady()
        h.viewModel.setRemoteTargetActive(true)
        val before = h.controller.commands.size
        h.viewModel.togglePlayPause()
        h.target().play()
        h.viewModel.togglePlayPause()
        h.target().seekTo(5.seconds)
        h.viewModel.seekTo(7.seconds)
        assertEquals(
            listOf("pause", "play", "pause", "seekTo(5s, User)", "seekTo(7s, User)"),
            h.controller.commands.drop(before),
        )
        h.clear()
    }
}
