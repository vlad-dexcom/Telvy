package tv.telvy.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.safeContentPadding
import tv.telvy.core.navigation.VideoRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * designsystem-v2 §3.5a, app-shells §3.2a (TV spacing audit, user: "cards look cut off when scrolling"): the shell
 * never pads a destination, so a scroller that takes the safe area as contentPadding draws a card scrolled partly
 * off-screen up to the screen edge, horizontally and vertically, instead of clipping it at the 48/27dp line.
 */
@OptIn(ExperimentalTestApi::class)
class TelvyAppEdgeToEdgeUiTest : TelvyAppUiTest() {
    private val card = Color(0xFF00C000)
    private var scope: CoroutineScope? = null
    private var scrollColumn: (suspend (Int) -> Unit)? = null
    private var scrollRow: (suspend (Int) -> Unit)? = null

    /** A detail destination (no chrome) of rows of solid cards, scrolled by the test. */
    private fun ComposeUiTest.edgeToEdgeApp() {
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(WIDTH.dp, HEIGHT.dp)) {
                TelvyAppContent(Modifier, DeviceType.Tv, nav) {
                    appDestinations(nav)
                    composable<VideoRoute> {
                        val safe = safeContentPadding
                        val start = safe.calculateStartPadding(LocalLayoutDirection.current)
                        val column = rememberLazyListState()
                        val row = rememberLazyListState()
                        scope = rememberCoroutineScope()
                        scrollColumn = { column.scrollBy(it.toFloat()) }
                        scrollRow = { row.scrollBy(it.toFloat()) }
                        LazyColumn(
                            state = column,
                            modifier = Modifier.fillMaxSize().testTag("column"),
                            contentPadding = PaddingValues(
                                top = safe.calculateTopPadding(),
                                bottom = safe.calculateBottomPadding(),
                            ),
                            verticalArrangement = Arrangement.spacedBy(40.dp),
                        ) {
                            items(ROWS) { r ->
                                LazyRow(
                                    state = if (r == 0) row else rememberLazyListState(),
                                    modifier = Modifier.fillMaxWidth().height(CARD.dp),
                                    contentPadding = PaddingValues(start = start, end = start),
                                    horizontalArrangement = Arrangement.spacedBy(40.dp),
                                ) {
                                    items(CARDS) { Box(Modifier.size(224.dp, CARD.dp).background(card)) }
                                }
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { nav.navigate(VideoRoute("aaaaaaaaaaa")) }
        waitForIdle()
    }

    private fun ComposeUiTest.scroll(block: suspend () -> Unit) {
        runOnIdle { scope!!.launch { block() } }
        waitForIdle()
    }

    private fun ComposeUiTest.isCard(xDp: Float, yDp: Float): Boolean {
        val map = onRoot().captureToImage().toPixelMap()
        val scale = map.width / WIDTH.toFloat()
        return map[(xDp * scale).toInt(), (yDp * scale).toInt()] == card
    }

    @Test
    fun cardsScrollToTheScreenEdgesWithoutClipping() = runDesktopComposeUiTest(WIDTH, HEIGHT) {
        start()
        edgeToEdgeApp()
        assertEquals(
            onRoot().getBoundsInRoot(),
            onNodeWithTag("column").getBoundsInRoot(),
            "the shell does not pad the destination",
        )
        // The first row's cards start on the 48dp start safe area, the first row on the 27dp top one.
        assertTrue(isCard(50f, 30f), "first card at the safe area")
        assertTrue(!isCard(44f, 30f) && !isCard(50f, 24f), "nothing before the safe area at rest")
        // A card scrolled partly past the start edge is drawn up to the screen edge (was cut at 48 − 12 = 36dp).
        scroll { scrollRow!!(100) }
        assertTrue(isCard(2f, 30f), "horizontal: card drawn up to the start screen edge")
        // A row scrolled partly past the top/bottom edge is drawn up to the screen edge (was cut at 27 − 12 = 15dp).
        scroll { scrollColumn!!(60) }
        assertTrue(isCard(150f, 2f), "vertical: card drawn up to the top screen edge")
        assertTrue(isCard(150f, HEIGHT - 2f), "vertical: card drawn up to the bottom screen edge")
    }

    private companion object {
        const val WIDTH = 960
        const val HEIGHT = 540
        const val CARD = 126
        const val ROWS = 6
        const val CARDS = 8
    }
}
