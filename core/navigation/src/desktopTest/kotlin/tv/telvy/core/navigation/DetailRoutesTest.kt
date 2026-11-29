package tv.telvy.core.navigation

import androidx.compose.foundation.text.BasicText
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
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** features-public AC-6 (argument validation) and AC-7 (back-stack rules of the navigation helpers). */
@OptIn(ExperimentalTestApi::class)
class DetailRoutesTest {
    private lateinit var nav: NavHostController

    private val a = "aaaaaaaaaaa"
    private val b = "bbbbbbbbbbb"

    private fun ComposeUiTest.host() {
        setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = HomeRoute) {
                composable<HomeRoute> { BasicText("home") }
                composable<VideoRoute> { BasicText("video") }
                composable<PlayerRoute> { BasicText("player") }
                composable<ChannelRoute> { BasicText("channel") }
                composable<PlaylistRoute> { BasicText("playlist") }
            }
        }
        waitForIdle()
    }

    /** Visible back stack (bottom to top) rendered as short labels, e.g. `[home, video:a, player:b]`. */
    private fun ComposeUiTest.stack(): List<String> = runOnIdle {
        nav.currentBackStack.value.filter { it.destination.route != null && it.destination.parent != null }
            .map { it.label() }
    }

    private fun ComposeUiTest.act(block: NavHostController.() -> Unit) {
        runOnIdle { nav.block() }
        waitForIdle()
    }

    @Test
    fun ac7OpenVideoPushesPlayerOnTvAndDetailsElsewhere() = runComposeUiTest {
        host()
        act { openVideo(a, directToPlayer = true) }
        assertEquals(listOf("home", "player:a"), stack())
        act { popBackStack() }
        act { openVideo(a, directToPlayer = false) }
        assertEquals(listOf("home", "video:a"), stack())
    }

    @Test
    fun ac7ReplacePlayerKeepsTheStackSize() = runComposeUiTest {
        host()
        act { openPlayer(PlayerRoute(a)) }
        act { replacePlayer(PlayerRoute(b)) }
        assertEquals(listOf("home", "player:b"), stack())
        act { replacePlayer(PlayerRoute(a, startPositionMs = 5_000)) }
        assertEquals(listOf("home", "player:a"), stack())
    }

    @Test
    fun ac7TvDetailsPlayReturnsToTheSamePlayer() = runComposeUiTest {
        host()
        act { openVideo(a, directToPlayer = true) }
        val player = runOnIdle { nav.currentBackStackEntry!!.id }
        act { navigate(VideoRoute(a)) }
        assertEquals(listOf("home", "player:a", "video:a"), stack())
        act { openPlayer(PlayerRoute(a)) }
        assertEquals(listOf("home", "player:a"), stack())
        assertEquals(player, runOnIdle { nav.currentBackStackEntry!!.id }, "same entry, not a new one")
    }

    @Test
    fun ac7AtMostOnePlayerOnTheStack() = runComposeUiTest {
        host()
        act { openVideo(a, directToPlayer = true) }
        act { navigate(VideoRoute(a)) }
        // A chapter of the same video (non-zero start) replaces the player.
        act { openPlayer(PlayerRoute(a, startPositionMs = 60_000)) }
        assertEquals(listOf("home", "player:a"), stack())
        // A related video opened from the details above the player replaces it.
        act { navigate(VideoRoute(a)) }
        act { openVideo(b, directToPlayer = true) }
        assertEquals(listOf("home", "player:b"), stack())
        // Phone/Desktop: details → Play → player; Back returns to the details.
        act { popBackStack() }
        act { openVideo(a, directToPlayer = false) }
        act { openPlayer(PlayerRoute(a)) }
        assertEquals(listOf("home", "video:a", "player:a"), stack())
        act { popBackStack() }
        assertEquals(listOf("home", "video:a"), stack())
    }

    @Test
    fun ac7BackFromADetailRouteReturnsToThePreviousDestination() = runComposeUiTest {
        host()
        act { navigate(ChannelRoute("c")) }
        act { navigate(PlaylistRoute("p")) }
        assertEquals(listOf("home", "channel", "playlist"), stack())
        act { popBackStack() }
        assertEquals(listOf("home", "channel"), stack())
    }

    @Test
    fun ac7OnlyThePlayerIsFullWindow() = runComposeUiTest {
        host()
        assertFalse(runOnIdle { nav.currentDestination.isFullWindow() })
        act { navigate(VideoRoute(a)) }
        assertFalse(runOnIdle { nav.currentDestination.isFullWindow() })
        act { openPlayer(PlayerRoute(a)) }
        assertTrue(runOnIdle { nav.currentDestination.isFullWindow() })
        assertFalse(null.isFullWindow())
    }

    @Test
    fun ac6RouteArgumentsAreValidatedAndClamped() {
        assertEquals(VideoId(a), VideoRoute(a).videoIdOrNull())
        assertNull(VideoRoute("x").videoIdOrNull())
        assertNull(ChannelRoute("abc").channelIdOrNull())
        val channel = "UC" + "c".repeat(22)
        assertEquals(ChannelId(channel), ChannelRoute(channel).channelIdOrNull())
        assertNull(PlaylistRoute("").playlistIdOrNull())
        assertEquals(PlaylistId("PLx"), PlaylistRoute("PLx").playlistIdOrNull())
        assertNull(PlayerRoute("bad id").videoIdOrNull())
        assertNull(PlayerRoute(a, playlistId = "bad id!").playlistIdOrNull())
        assertNull(PlayerRoute(a).playlistIdOrNull())
        assertEquals(PlaylistId("PLx"), PlayerRoute(a, playlistId = "PLx").playlistIdOrNull())
        assertEquals(Duration.ZERO, PlayerRoute(a, startPositionMs = -5).startPosition)
        assertEquals(42.seconds, PlayerRoute(a, startPositionMs = 42_000).startPosition)
    }
}

private fun NavBackStackEntry.label(): String {
    val d = destination
    return when {
        d.hasRoute<HomeRoute>() -> "home"
        d.hasRoute<VideoRoute>() -> "video:" + toRoute<VideoRoute>().videoId.take(1)
        d.hasRoute<PlayerRoute>() -> "player:" + toRoute<PlayerRoute>().videoId.take(1)
        d.hasRoute<ChannelRoute>() -> "channel"
        d.hasRoute<PlaylistRoute>() -> "playlist"
        else -> d.route.orEmpty()
    }
}
