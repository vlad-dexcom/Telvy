package tv.telvy.app

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.NavigationLayout
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.LibraryRoute
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.navigation.SettingsRoute
import kotlin.math.abs

/** navigation-restyle test fixtures: the dark palette, content stand-ins and pixel probes (density 1: 1dp = 1px). */
internal val NavColors = darkTelvyColors()

/** Content colour that no navigation colour comes close to. */
internal val ContentProbe = Color(0xFF00FF00)

/** Layout passes of the content stand-ins, per tag (AC-13). */
internal val contentLayouts = mutableMapOf<String, Int>()

/**
 * [count] focusable 160×40dp blocks tagged `<prefix>-<n>` at the content's start edge; with [initial] the first takes
 * focus on start, like Home's first card.
 */
@Composable
internal fun ContentBlocks(prefix: String, count: Int = 4, initial: Boolean = false) {
    Column(Modifier.fillMaxSize().testTag(prefix), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        repeat(count) { index ->
            val tag = "$prefix-$index"
            val base = Modifier
                .testTag(tag)
                .layout { measurable, constraints ->
                    contentLayouts[tag] = (contentLayouts[tag] ?: 0) + 1
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
                .size(160.dp, 40.dp)
                .background(ContentProbe)
            val requester = remember { FocusRequester() }
            Box(if (initial && index == 0) base.initialFocus(requester).focusable() else base.focusable())
        }
    }
}

/** TelvyAppContent with stand-in destinations: [home] etc. replace the real screens. */
@OptIn(ExperimentalTestApi::class)
@Suppress("UnnecessaryAbstractClass") // Base for the navigation-restyle UI test classes; never run on its own.
internal abstract class NavigationRestyleUiTest : TelvyAppUiTest() {
    protected fun ComposeUiTest.shell(
        deviceType: DeviceType,
        homeInitialFocus: Boolean = false,
        settings: @Composable () -> Unit = { ContentBlocks("settings") },
        home: @Composable () -> Unit = { ContentBlocks("home", initial = homeInitialFocus) },
    ) {
        setContent {
            nav = rememberNavController()
            TelvyAppContent(Modifier, deviceType, nav) {
                composable<HomeRoute> { home() }
                composable<SearchRoute> { ContentBlocks("search") }
                composable<LibraryRoute> { ContentBlocks("library") }
                composable<SettingsRoute> { settings() }
            }
        }
        waitForIdle()
    }

    protected fun ComposeUiTest.navigation(layout: NavigationLayout): SemanticsNodeInteraction =
        onNodeWithTag(navigationTestTag(layout))

    protected fun ComposeUiTest.panel(): SemanticsNodeInteraction = onNodeWithTag(NavigationDrawerPanelTestTag)

    protected fun ComposeUiTest.indicator(destination: tv.telvy.core.navigation.TopLevelDestination) =
        onNodeWithTag(navigationIndicatorTestTag(destination), useUnmergedTree = true)
}

/** Whole-window pixels at density 1. */
@OptIn(ExperimentalTestApi::class)
internal class WindowPixels(test: ComposeUiTest) {
    val image: ImageBitmap = test.onRoot().captureToImage()
    private val map: PixelMap = image.toPixelMap()

    operator fun get(x: Dp, y: Dp): Color =
        map[x.value.toInt().coerceIn(0, map.width - 1), y.value.toInt().coerceIn(0, map.height - 1)]

    fun all(rect: DpRect): List<Color> {
        val l = rect.left.value.toInt().coerceAtLeast(0)
        val t = rect.top.value.toInt().coerceAtLeast(0)
        val r = rect.right.value.toInt().coerceAtMost(map.width)
        val b = rect.bottom.value.toInt().coerceAtMost(map.height)
        return (t until b).flatMap { y -> (l until r).map { x -> map[x, y] } }
    }
}

/** The expanded TV drawer's scrim (§3.8) at [x] over [under]: flat 0.88 up to 240dp, then linear to 0.08 at [end]. */
internal fun drawerScrimOver(under: Color, x: Dp, end: Dp = 960.dp): Color {
    val t = ((x - 240.dp) / (end - 240.dp)).coerceIn(0f, 1f)
    val alpha = DrawerScrimStartAlpha + (DrawerScrimEndAlpha - DrawerScrimStartAlpha) * t
    return NavColors.scrim.copy(alpha = alpha).compositeOver(under)
}

internal fun Color.near(other: Color, tolerance: Float = 3f / 255f): Boolean =
    abs(red - other.red) <= tolerance && abs(green - other.green) <= tolerance &&
        abs(blue - other.blue) <= tolerance && abs(alpha - other.alpha) <= tolerance

internal fun SemanticsNodeInteraction.bounds(): DpRect = getBoundsInRoot()

internal fun DpRect.inflate(by: Dp): DpRect = DpRect(left - by, top - by, right + by, bottom + by)

internal fun assertNear(expected: Dp, actual: Dp, message: String, tolerance: Dp = 0.5.dp) {
    kotlin.test.assertTrue(
        abs((expected - actual).value) <= tolerance.value,
        "$message: expected $expected, was $actual"
    )
}
