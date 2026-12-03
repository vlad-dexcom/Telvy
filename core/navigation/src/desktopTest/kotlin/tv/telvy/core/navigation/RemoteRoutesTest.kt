package tv.telvy.core.navigation

import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * remote-control AC-42: `PlayerRoute.remoteQueue` through navigation; routes without the field decode as false.
 * remote-sender AC-S42: the sender routes round-trip (no deep link: TelvyAppRemoteSenderUiTest).
 */
@OptIn(ExperimentalTestApi::class)
class RemoteRoutesTest {
    private lateinit var nav: NavHostController

    @Test
    fun remoteControlAc42RemoteQueueRoundTripsAndDefaultsToFalse() = runComposeUiTest {
        setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = HomeRoute) {
                composable<HomeRoute> { BasicText("home") }
                composable<PlayerRoute> { BasicText("player") }
                composable<RemoteLinkCodeRoute> { BasicText("link") }
            }
        }
        waitForIdle()
        val route = PlayerRoute("aaaaaaaaaaa", "PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG", 12_000, remoteQueue = true)
        runOnIdle { nav.navigate(route) }
        waitForIdle()
        assertEquals(route, runOnIdle { nav.currentBackStackEntry!!.toRoute<PlayerRoute>() })
        // A route string written before the field existed (e.g. restored state of an older version).
        val old = runOnIdle {
            val pattern = checkNotNull(nav.currentBackStackEntry!!.destination.route)
            pattern.substringBefore('/') + "/bbbbbbbbbbb"
        }
        runOnIdle { nav.navigate(old) }
        waitForIdle()
        val decoded = runOnIdle { nav.currentBackStackEntry!!.toRoute<PlayerRoute>() }
        assertEquals("bbbbbbbbbbb", decoded.videoId)
        assertFalse(decoded.remoteQueue)
        runOnIdle { nav.navigate(RemoteLinkCodeRoute) }
        waitForIdle()
        assertTrue(runOnIdle { nav.currentBackStackEntry!!.destination.route!!.endsWith("RemoteLinkCodeRoute") })
    }

    @Test
    fun senderAcS42SenderRoutesRoundTripWithoutDeepLinks() = runComposeUiTest {
        setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = HomeRoute) {
                composable<HomeRoute> { BasicText("home") }
                composable<RemoteSenderConnectRoute> { BasicText("connect") }
                composable<RemoteSenderControlRoute> { BasicText("control") }
            }
        }
        waitForIdle()
        runOnIdle { nav.navigate(RemoteSenderConnectRoute) }
        waitForIdle()
        assertEquals(
            RemoteSenderConnectRoute,
            runOnIdle { nav.currentBackStackEntry!!.toRoute<RemoteSenderConnectRoute>() },
        )
        runOnIdle { nav.navigate(RemoteSenderControlRoute) }
        waitForIdle()
        assertEquals(
            RemoteSenderControlRoute,
            runOnIdle { nav.currentBackStackEntry!!.toRoute<RemoteSenderControlRoute>() },
        )
    }
}
