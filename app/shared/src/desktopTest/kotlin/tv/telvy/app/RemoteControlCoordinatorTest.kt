package tv.telvy.app

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.SettingsRoute
import tv.telvy.core.navigation.SignInRoute
import tv.telvy.core.navigation.UpdateRoute
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.core.testing.FakeClock
import tv.telvy.data.remote.api.RemoteCommand
import tv.telvy.data.remote.api.RemotePlayState
import tv.telvy.data.remote.api.RemotePlaybackStatus
import tv.telvy.data.remote.api.RemotePlaybackTarget
import tv.telvy.data.remote.api.RemoteQueue
import tv.telvy.data.remote.testing.FakeRemotePlaybackHub
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** remote-control AC-43, AC-44 (coordinator part) and AC-45: [RemoteControlCoordinator]. */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // one test per hold scenario, plus helpers
class RemoteControlCoordinatorTest {
    private val a = VideoId("aaaaaaaaaaa")
    private val b = VideoId("bbbbbbbbbbb")
    private val c = VideoId("ccccccccccc")
    private val list = PlaylistId("PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG")

    private class RecordingTarget : RemotePlaybackTarget {
        val calls = mutableListOf<String>()
        override val status: StateFlow<RemotePlaybackStatus> = MutableStateFlow(
            RemotePlaybackStatus(null, RemotePlayState.Idle, Duration.ZERO, null, Duration.ZERO, 100, false),
        )

        override fun play() {
            calls += "play"
        }

        override fun pause() {
            calls += "pause"
        }

        override fun seekTo(position: Duration) {
            calls += "seekTo($position)"
        }

        override fun setVolume(volume: Float) {
            calls += "setVolume($volume)"
        }

        override fun stop() {
            calls += "stop"
        }
    }

    private lateinit var nav: NavHostController
    private val fake = FakeRemotePlaybackHub()
    private val hub = AppRemotePlaybackHub(fake)
    private val backup = MutableStateFlow(false)
    private val clock = FakeClock()
    private var account: String? = "acc-1"

    /** When set, the account lookup suspends until it completes (it runs on IO in the app). */
    private var gate: CompletableDeferred<Unit>? = null
    private val visited = mutableListOf<String>()

    private fun ComposeUiTest.host() {
        val coordinator = RemoteControlCoordinator(hub, backup, clock) {
            gate?.await()
            account
        }
        setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = HomeRoute) {
                composable<HomeRoute> { BasicText("home") }
                composable<PlayerRoute> { BasicText("player") }
                composable<VideoRoute> { BasicText("video") }
                composable<SignInRoute> { BasicText("signin") }
                composable<UpdateRoute> { BasicText("update") }
                composable<SettingsRoute> { BasicText("settings") }
            }
            LaunchedEffect(Unit) {
                nav.currentBackStackEntryFlow.collect { visited += it.label() }
            }
            LaunchedEffect(Unit) { coordinator.run(nav) }
        }
        waitForIdle()
    }

    private fun NavBackStackEntry.label(): String {
        val d = destination
        return when {
            d.hasRoute<PlayerRoute>() -> toRoute<PlayerRoute>().let {
                "player:${it.videoId}@${it.startPositionMs}${if (it.remoteQueue) ":remote" else ""}"
            }
            d.hasRoute<HomeRoute>() -> "home"
            d.hasRoute<VideoRoute>() -> "video"
            d.hasRoute<SignInRoute>() -> "signin"
            d.hasRoute<UpdateRoute>() -> "update"
            d.hasRoute<SettingsRoute>() -> "settings"
            else -> "other"
        }
    }

    private fun ComposeUiTest.stack(): List<String> = runOnIdle {
        nav.currentBackStack.value.filter { it.destination.parent != null }.map { it.label() }
    }

    private fun ComposeUiTest.send(command: RemoteCommand) {
        if (command is RemoteCommand.PlayQueue) fake.queue.value = command.queue
        runOnIdle { fake.emit(command) }
        waitForIdle()
    }

    private fun ComposeUiTest.go(route: Any) {
        runOnIdle { nav.navigate(route) }
        waitForIdle()
    }

    private fun queue(index: Int = 0) = checkNotNull(RemoteQueue.of(listOf(a, b, c), index, list))

    /** AC-43: PlayQueue opens/replaces the one PlayerRoute; nothing ever reaches a non-player route. */
    @Test
    fun remoteControlAc43PlayQueueNavigatesOnlyToThePlayer() = runComposeUiTest {
        host()
        send(RemoteCommand.PlayQueue(queue(), 12.seconds))
        assertEquals(listOf("home", "player:aaaaaaaaaaa@12000:remote"), stack())
        go(VideoRoute(a.value))
        send(RemoteCommand.PlayQueue(queue(1), Duration.ZERO))
        assertEquals(listOf("home", "player:bbbbbbbbbbb@0:remote"), stack())
        send(RemoteCommand.Next)
        assertEquals(listOf("home", "player:ccccccccccc@0:remote"), stack())
        assertEquals(listOf(c), fake.moves)
        // At the end of the queue Next is a no-op; Previous goes back.
        send(RemoteCommand.Next)
        assertEquals(listOf("home", "player:ccccccccccc@0:remote"), stack())
        send(RemoteCommand.Previous)
        assertEquals(listOf("home", "player:bbbbbbbbbbb@0:remote"), stack())
        // Every other command (no player registered) navigates nowhere.
        listOf(
            RemoteCommand.UpdateQueue(queue(1)),
            RemoteCommand.Pause,
            RemoteCommand.SeekTo(3.seconds),
            RemoteCommand.SetVolume(10, null),
            RemoteCommand.Stop,
        ).forEach { send(it) }
        assertEquals(listOf("home", "player:bbbbbbbbbbb@0:remote"), stack())
        assertTrue(visited.all { it == "home" || it == "video" || it.startsWith("player:") }, visited.toString())
    }

    /** AC-43: on SignIn/Update/settings backup, navigation is held (latest only), applied on leaving, or dropped. */
    @Test
    fun remoteControlAc43HeldWhileASecurityFlowIsOnTop() = runComposeUiTest {
        host()
        go(SignInRoute)
        send(RemoteCommand.PlayQueue(queue(), Duration.ZERO))
        send(RemoteCommand.PlayQueue(queue(2), Duration.ZERO))
        send(RemoteCommand.Next)
        assertEquals(listOf("home", "signin"), stack())
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        // Only the latest held command applies: Next, at the end of the queue, is a no-op (the PlayQueues are gone).
        assertEquals(listOf("home"), stack())
        go(UpdateRoute)
        send(RemoteCommand.PlayQueue(queue(1), Duration.ZERO))
        assertEquals(listOf("home", "update"), stack())
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        assertEquals(listOf("home", "player:bbbbbbbbbbb@0:remote"), stack())
        // Settings import/export flow.
        go(SettingsRoute)
        backup.value = true
        send(RemoteCommand.PlayQueue(queue(0), Duration.ZERO))
        assertEquals(listOf("home", "player:bbbbbbbbbbb@0:remote", "settings"), stack())
        backup.value = false
        waitForIdle()
        assertEquals(listOf("home", "player:aaaaaaaaaaa@0:remote"), stack())
    }

    @Test
    fun remoteControlAc43HeldCommandExpiresAndIsDroppedOnAccountChange() = runComposeUiTest {
        host()
        go(SignInRoute)
        send(RemoteCommand.PlayQueue(queue(), Duration.ZERO))
        clock.advanceBy(5.minutes + 1.seconds)
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        assertEquals(listOf("home"), stack())
        // Signed in (account changed) while held: dropped.
        go(SignInRoute)
        send(RemoteCommand.PlayQueue(queue(), Duration.ZERO))
        account = "acc-2"
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        assertEquals(listOf("home"), stack())
        // Same account, within 5 min: applied.
        go(SignInRoute)
        send(RemoteCommand.PlayQueue(queue(), Duration.ZERO))
        clock.advanceBy(4.minutes)
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        assertEquals(listOf("home", "player:aaaaaaaaaaa@0:remote"), stack())
    }

    /** AC-44 (coordinator part), AC-45: player commands reach the registered player, or are dropped; mute. */
    @Test
    fun remoteControlAc44Ac45PlayerCommandsAndVolume() = runComposeUiTest {
        host()
        // No player and no queue: dropped; Play with a queue reopens its current video.
        send(RemoteCommand.Play)
        assertEquals(listOf("home"), stack())
        fake.queue.value = queue(1)
        send(RemoteCommand.Play)
        assertEquals(listOf("home", "player:bbbbbbbbbbb@0:remote"), stack())
        val target = RecordingTarget()
        val registration = hub.register(target)
        listOf(
            RemoteCommand.Play,
            RemoteCommand.Pause,
            RemoteCommand.SeekTo(42.seconds),
            RemoteCommand.SetVolume(40, null),
            RemoteCommand.SetVolume(40, true),
            RemoteCommand.SetVolume(0, false),
            RemoteCommand.Stop,
        ).forEach { send(it) }
        assertEquals(
            listOf("play", "pause", "seekTo(42s)", "setVolume(0.4)", "setVolume(0.0)", "setVolume(0.4)", "stop"),
            target.calls,
        )
        registration.close()
        send(RemoteCommand.Pause)
        assertEquals(7, target.calls.size)
        assertEquals(listOf("home", "player:bbbbbbbbbbb@0:remote"), stack())
    }

    private fun ComposeUiTest.open(next: CompletableDeferred<Unit>) {
        runOnIdle { next.complete(Unit) }
        waitForIdle()
    }

    /** AC-43 (decision 10): a flow left while the account was being read gets the command at once, not later. */
    @Test
    fun remoteControlAc43FlowLeftDuringTheAccountLookupIsNotHeldForLater() = runComposeUiTest {
        host()
        go(SignInRoute)
        val lookup = CompletableDeferred<Unit>().also { gate = it }
        send(RemoteCommand.PlayQueue(queue(), Duration.ZERO))
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        open(lookup)
        assertEquals(listOf("home", "player:aaaaaaaaaaa@0:remote"), stack())
        // Nothing stays held: the next SignIn and its exit navigate nowhere.
        gate = null
        go(SignInRoute)
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        assertEquals(listOf("home", "player:aaaaaaaaaaa@0:remote"), stack())
    }

    /** AC-43 (decision 10): a secure flow entered while the release read the account is never replaced. */
    @Test
    fun remoteControlAc43SecureFlowEnteredDuringTheReleaseKeepsTheHold() = runComposeUiTest {
        host()
        go(SignInRoute)
        send(RemoteCommand.PlayQueue(queue(), Duration.ZERO))
        val lookup = CompletableDeferred<Unit>().also { gate = it }
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        go(UpdateRoute)
        open(lookup)
        assertEquals(listOf("home", "update"), stack())
        gate = null
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        assertEquals(listOf("home", "player:aaaaaaaaaaa@0:remote"), stack())
    }

    /** AC-43: a newer command that arrives while the held one waits for the account wins; the older is dropped. */
    @Test
    fun remoteControlAc43NewerCommandWinsOverTheHeldOne() = runComposeUiTest {
        host()
        go(SignInRoute)
        send(RemoteCommand.PlayQueue(queue(), Duration.ZERO))
        val lookup = CompletableDeferred<Unit>().also { gate = it }
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        send(RemoteCommand.PlayQueue(queue(2), Duration.ZERO))
        assertEquals(listOf("home", "player:ccccccccccc@0:remote"), stack())
        open(lookup)
        assertEquals(listOf("home", "player:ccccccccccc@0:remote"), stack())
    }
}
