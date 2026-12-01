package tv.telvy.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.NavigationLayout
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** navigation-restyle §3.3, §3.6: icons and anatomy (AC-2…AC-5), states (AC-6…AC-10), Back (AC-22), AC-23. */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions", "LargeClass") // One test per acceptance criterion, plus helpers.
internal class NavigationAnatomyUiTest : NavigationRestyleUiTest() {
    private val previousLocale = Locale.getDefault()
    private val english = listOf("Home", "Search", "Library", "Settings")
    private val russian = listOf("Главная", "Поиск", "Библиотека", "Настройки")

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previousLocale)

    private val iconNodes = SemanticsMatcher.keyIsDefined(NavigationIconKey)

    /** Item icons, labels and accessibility in the current layout; [selected] draws its `selectedIcon`. */
    private fun ComposeUiTest.assertItems(labels: List<String>, selected: TopLevelDestination) {
        TopLevelDestination.entries.forEachIndexed { index, destination ->
            val node = item(destination).assertTextEquals(labels[index]).fetchSemanticsNode()
            val expected = if (destination == selected) destination.selectedIcon else destination.icon
            assertEquals(expected, node.config[NavigationIconKey], "icon of $destination")
            assertNull(node.config.getOrNull(SemanticsProperties.ContentDescription), "$destination description")
        }
        val icons = onAllNodes(iconNodes, useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(TopLevelDestination.entries.size, icons.size)
        icons.forEach { assertNull(it.config.getOrNull(SemanticsProperties.ContentDescription), "icon description") }
    }

    private fun anatomyInEveryLayout(labels: List<String>) {
        runDesktopComposeUiTest(360, 640) {
            start()
            shell(DeviceType.Phone)
            navigation(NavigationLayout.BottomBar).assertExists()
            assertItems(labels, TopLevelDestination.Home)
        }
        stopKoin()
        runDesktopComposeUiTest(800, 600) {
            start()
            shell(DeviceType.Desktop)
            navigation(NavigationLayout.NavigationRail).assertExists()
            assertItems(labels, TopLevelDestination.Home)
        }
        stopKoin()
        runDesktopComposeUiTest(1280, 800) {
            start()
            shell(DeviceType.Desktop)
            navigation(NavigationLayout.SideMenu).assertExists()
            assertItems(labels, TopLevelDestination.Home)
        }
        stopKoin()
        runDesktopComposeUiTest(960, 540) {
            start()
            shell(DeviceType.Tv, homeInitialFocus = true)
            assertNear(72.dp, panel().bounds().width, "collapsed")
            assertItems(labels, TopLevelDestination.Home)
            press(Key.DirectionLeft)
            assertNear(240.dp, panel().bounds().width, "expanded")
            assertItems(labels, TopLevelDestination.Home)
        }
    }

    /** AC-2: every layout draws the mapped icon; items expose only their localized label (English). */
    @Test
    fun ac2IconsAndLabelsEnglish() = anatomyInEveryLayout(english)

    /** AC-2: the same with the Russian locale. */
    @Test
    fun ac2IconsAndLabelsRussian() {
        Locale.setDefault(Locale.forLanguageTag("ru"))
        anatomyInEveryLayout(russian)
    }

    private fun ComposeUiTest.textLayout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }

    /** AC-3: 56dp bar across the window, items ≥ 48×48dp, labels drawn on one line (Russian too). */
    @Test
    fun ac3BottomBarGeometry() {
        listOf(english, russian).forEach { labels ->
            Locale.setDefault(if (labels == russian) Locale.forLanguageTag("ru") else Locale.ENGLISH)
            runDesktopComposeUiTest(360, 640) {
                start()
                shell(DeviceType.Phone)
                val bar = navigation(NavigationLayout.BottomBar).bounds()
                assertNear(56.dp, bar.height, "bar height")
                assertNear(360.dp, bar.width, "bar width")
                assertNear(640.dp, bar.bottom, "bar at the bottom")
                TopLevelDestination.entries.forEachIndexed { index, destination ->
                    val item = item(destination).bounds()
                    assertTrue(item.width >= 48.dp && item.height >= 48.dp, "$destination target $item")
                    val label = onNode(hasText(labels[index]), useUnmergedTree = true).bounds()
                    assertTrue(label.width > 0.dp && label.left >= item.left && label.right <= item.right, "$label")
                    assertTrue(label.bottom <= bar.bottom, "label clipped by the bar")
                    val layout = textLayout(labels[index])
                    assertEquals(1, layout.lineCount, "${labels[index]} wraps")
                    // Drawn: label pixels differ from the bar colour.
                    assertTrue(WindowPixels(this).all(label).any { !it.near(NavColors.surfaceLow) }, "not drawn")
                }
            }
            stopKoin()
        }
    }

    /** AC-4: the bar is opaque: content drawn under it never shows through. */
    @Test
    fun ac4BottomBarIsOpaque() = runDesktopComposeUiTest(360, 640) {
        start()
        shell(DeviceType.Phone) {
            // Content that overflows downwards under the bar.
            Box(
                Modifier
                    .fillMaxSize()
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(
                            Constraints.fixed(constraints.maxWidth, constraints.maxHeight + 100),
                        )
                        layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, 0) }
                    }
                    .background(ContentProbe),
            )
        }
        val bar = navigation(NavigationLayout.BottomBar).bounds()
        val pixels = WindowPixels(this)
        assertTrue(pixels[180.dp, bar.top - 4.dp].near(ContentProbe), "content right above the bar")
        val greenish = pixels.all(bar).count { it.green > it.red + 0.2f && it.green > it.blue + 0.2f }
        assertEquals(0, greenish, "content pixels show through the bar")
        // An empty spot of the bar is exactly surfaceLow (not blended).
        assertTrue(pixels[bar.left + 2.dp, bar.bottom - 2.dp].near(NavColors.surfaceLow))
    }

    /** AC-5: rail 96dp with icon above label, side menu 240dp with icon beside label; focus/hover keep widths. */
    @Test
    fun ac5DesktopRailAndSideMenu() {
        val cases = listOf(800 to NavigationLayout.NavigationRail, 1280 to NavigationLayout.SideMenu)
        cases.forEach { (width, layout) ->
            runDesktopComposeUiTest(width, 800) {
                start()
                shell(DeviceType.Desktop)
                val expected = if (layout == NavigationLayout.NavigationRail) 96.dp else 240.dp
                assertNear(expected, navigation(layout).bounds().width, "$layout width")
                val icon = onAllNodes(iconNodes, useUnmergedTree = true).onFirst().bounds()
                val label = onNode(hasText("Home"), useUnmergedTree = true).bounds()
                if (layout == NavigationLayout.NavigationRail) {
                    assertTrue(icon.bottom <= label.top, "icon above label: $icon / $label")
                } else {
                    assertTrue(icon.right <= label.left && icon.bottom > label.top, "icon beside label")
                }
                item(TopLevelDestination.Search).requestFocus()
                item(TopLevelDestination.Library).performMouseInput { moveTo(center) }
                waitForIdle()
                assertNear(expected, navigation(layout).bounds().width, "$layout width while focused/hovered")
            }
            stopKoin()
        }
    }

    private fun ComposeUiTest.assertIndicator(selected: TopLevelDestination, topEdge: Boolean) {
        TopLevelDestination.entries.filter { it != selected }.forEach { indicator(it).assertDoesNotExist() }
        val bar = indicator(selected).bounds()
        val item = item(selected).bounds()
        if (topEdge) {
            assertNear(3.dp, bar.height, "indicator thickness")
            assertNear(item.top, bar.top, "on the top edge")
            assertNear(56.dp, bar.width, "as wide as the icon plate")
        } else {
            assertNear(3.dp, bar.width, "indicator thickness")
            assertNear(item.left, bar.left, "on the start edge")
        }
    }

    private fun ComposeUiTest.indicatorFollowsSelection(topEdge: Boolean) {
        assertIndicator(TopLevelDestination.Home, topEdge)
        item(TopLevelDestination.Library).performClick()
        waitForIdle()
        assertIndicator(TopLevelDestination.Library, topEdge)
    }

    /** AC-6: one 3dp indicator on the selected item (top edge in the bar, start edge elsewhere); follows selection. */
    @Test
    fun ac6IndicatorInEveryLayout() {
        runDesktopComposeUiTest(360, 640) {
            start()
            shell(DeviceType.Phone)
            indicatorFollowsSelection(topEdge = true)
        }
        stopKoin()
        runDesktopComposeUiTest(800, 600) {
            start()
            shell(DeviceType.Desktop)
            indicatorFollowsSelection(topEdge = false)
        }
        stopKoin()
        runDesktopComposeUiTest(1280, 800) {
            start()
            shell(DeviceType.Desktop)
            indicatorFollowsSelection(topEdge = false)
        }
        stopKoin()
        runDesktopComposeUiTest(960, 540) {
            start()
            shell(DeviceType.Tv, homeInitialFocus = true)
            assertIndicator(TopLevelDestination.Home, topEdge = false) // Collapsed.
            press(Key.DirectionLeft)
            press(Key.DirectionDown)
            press(Key.DirectionDown)
            press(Key.Enter)
            // §3.8 (AC-35): selecting closes the drawer and focuses Library.
            assertNear(72.dp, panel().bounds().width, "collapsed after select")
            assertIndicator(TopLevelDestination.Library, topEdge = false)
        }
    }

    /** AC-7: selected label and icon pixels are `primary`, unselected ones are not; no `primary` fill. */
    @Test
    fun ac7SelectedIsGoldContentWithoutFill() = runDesktopComposeUiTest(1280, 800) {
        start()
        shell(DeviceType.Desktop)
        val pixels = WindowPixels(this)
        val gold = { rect: DpRect -> pixels.all(rect).count { it.near(NavColors.primary, 0.1f) } }
        val icons = onAllNodes(iconNodes, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
        val homeIcon = onAllNodes(iconNodes, useUnmergedTree = true)[0].bounds()
        val searchIcon = onAllNodes(iconNodes, useUnmergedTree = true)[1].bounds()
        assertEquals(4, icons.size)
        assertTrue(gold(homeIcon) > 20, "selected icon is primary")
        assertEquals(0, gold(searchIcon), "unselected icon is not primary")
        val homeLabel = onNode(hasText("Home"), useUnmergedTree = true).bounds()
        val searchLabel = onNode(hasText("Search"), useUnmergedTree = true).bounds()
        assertTrue(gold(homeLabel) > 0, "selected label is primary")
        assertEquals(0, gold(searchLabel), "unselected label is not primary")
        val home = item(TopLevelDestination.Home).bounds()
        val background = pixels[home.right - 6.dp, home.top + 6.dp]
        assertFalse(background.near(NavColors.primary, 0.1f), "selected fill")
        assertTrue(background.near(NavColors.surfaceLow), "no fill: $background")
    }

    private fun ComposeUiTest.region(destination: TopLevelDestination): List<androidx.compose.ui.graphics.Color> =
        WindowPixels(this).all(item(destination).bounds().inflate(6.dp))

    /** AC-8, AC-10 (TV, Remote): default / selected / focused / focused+selected are four distinct looks. */
    @Test
    fun ac8TvFourStatesAreDistinct() = runDesktopComposeUiTest(960, 540) {
        start()
        shell(DeviceType.Tv)
        press(Key.DirectionLeft) // §3.8: launch focus is not in the drawer.
        item(TopLevelDestination.Home).assertIsFocused() // Expanded, Search neither focused nor selected.
        val search = TopLevelDestination.Search
        val bounds = item(search).bounds()
        val fillAt = { WindowPixels(this)[bounds.right - 6.dp, bounds.top + bounds.height / 2] }
        // Start side: the neighbours' rings reach into the 8dp gaps above and below.
        val ringAt = { WindowPixels(this)[bounds.left - 4.dp, bounds.top + bounds.height / 2] }

        // §3.8: the items sit on the drawer's scrim (no panel background): no fill and no ring.
        val plain = { !fillAt().near(NavColors.surfaceActive) && !ringAt().near(NavColors.focusRing) }
        val default = region(search)
        assertTrue(plain(), "default")
        indicator(search).assertDoesNotExist()

        item(search).requestFocus()
        waitForIdle()
        assertEquals(bounds, item(search).bounds(), "AC-10: no focus scale")
        val focused = region(search)
        assertTrue(fillAt().near(NavColors.surfaceActive), "focused fill")
        assertTrue(ringAt().near(NavColors.focusRing), "focused ring")

        press(Key.Enter)
        item(search).requestFocus() // §3.8 (AC-35): the select moved focus into Search.
        waitForIdle()
        item(search).assertIsFocused()
        val focusedSelected = region(search)
        assertTrue(fillAt().near(NavColors.surfaceActive) && ringAt().near(NavColors.focusRing), "focused+selected")
        indicator(search).assertExists()

        item(TopLevelDestination.Home).requestFocus()
        waitForIdle()
        assertEquals(bounds, item(search).bounds(), "AC-10: no focus scale")
        val selected = region(search)
        assertTrue(plain(), "selected")
        indicator(search).assertExists()

        val all = listOf(default, focused, focusedSelected, selected)
        all.forEachIndexed { i, a -> all.drop(i + 1).forEach { b -> assertNotEquals(a, b, "captures $i") } }
    }

    private fun ComposeUiTest.focusLooksUnfocused(destination: TopLevelDestination) {
        val bounds = item(destination).bounds()
        val before = region(destination)
        item(destination).requestFocus()
        waitForIdle()
        item(destination).assertIsFocused()
        assertEquals(bounds, item(destination).bounds(), "AC-10: no focus scale")
        assertEquals(before, region(destination), "focused $destination differs outside Remote")
    }

    /** AC-9, AC-10: with Mouse (Desktop) and Touch (Phone) a focused item looks unfocused. */
    @Test
    fun ac9NoFocusTreatmentOutsideRemote() {
        runDesktopComposeUiTest(1280, 800) {
            start()
            shell(DeviceType.Desktop)
            focusLooksUnfocused(TopLevelDestination.Search)
        }
        stopKoin()
        runDesktopComposeUiTest(800, 600) {
            start()
            shell(DeviceType.Desktop)
            focusLooksUnfocused(TopLevelDestination.Search)
        }
        stopKoin()
        runDesktopComposeUiTest(360, 640) {
            start()
            shell(DeviceType.Phone)
            focusLooksUnfocused(TopLevelDestination.Search)
            focusLooksUnfocused(TopLevelDestination.Home)
        }
    }

    /** AC-23: the destination → icon mapping of §3.6. */
    @Test
    fun ac23IconMapping() {
        val expected = mapOf(
            TopLevelDestination.Home to (TelvyIcon.Home to TelvyIcon.HomeFilled),
            TopLevelDestination.Search to (TelvyIcon.Search to TelvyIcon.SearchFilled),
            TopLevelDestination.Library to (TelvyIcon.Library to TelvyIcon.LibraryFilled),
            TopLevelDestination.Settings to (TelvyIcon.Settings to TelvyIcon.SettingsFilled),
        )
        TopLevelDestination.entries.forEach { destination ->
            assertEquals(expected.getValue(destination), destination.icon to destination.selectedIcon)
        }
    }

    /** AC-23: a selected item draws `selectedIcon`, unselected ones `icon`, also after the selection moves. */
    @Test
    fun ac23SelectedItemDrawsSelectedIcon() = runDesktopComposeUiTest(1280, 800) {
        start()
        shell(DeviceType.Desktop)
        assertItems(english, TopLevelDestination.Home)
        item(TopLevelDestination.Settings).performClick()
        waitForIdle()
        assertItems(english, TopLevelDestination.Settings)
    }

    private val clips = (0 until 4).map {
        Video(
            id = VideoId("v" + it.toString().padStart(10, '0')),
            title = "Clip $it",
            channel = ChannelRef(ChannelId("UC" + "c".repeat(22)), "Channel"),
            duration = null,
            viewCount = null,
            publishedAt = null,
            thumbnails = emptyList(),
            isLive = false,
        )
    }

    /** AC-22 (TV): Home card (not the first) → player → Back returns focus to that card; the drawer stays collapsed. */
    @Test
    fun ac22BackRestoresTheCardWithTheDrawerCollapsed() = runDesktopComposeUiTest(1280, 720) {
        val source = FakeYouTubeSource().apply { trendingResult = AppResult.Success(Page(clips, next = null)) }
        start(module { single<YouTubeSource> { source } })
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(1280.dp, 720.dp)) {
                TelvyAppContent(Modifier, DeviceType.Tv, nav) {
                    appDestinations(nav)
                    composable<PlayerRoute> { BasicText("player") }
                }
            }
        }
        val card = { n: Int -> onAllNodes(hasContentDescription("Clip $n", substring = true)).onFirst() }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodes(hasContentDescription("Clip 0", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        // continue-watching §3.5: initial focus waits (at most RowSettleWait) for the Continue watching row.
        waitUntil(timeoutMillis = 5_000) {
            card(0).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true
        }
        press(Key.DirectionRight)
        card(1).assertIsFocused()
        assertNear(72.dp, panel().bounds().width, "collapsed")
        press(Key.Enter)
        assertTrue(runOnIdle { nav.currentDestination?.hasRoute<PlayerRoute>() == true })
        press(Key.Back)
        waitForIdle()
        assertEquals(TopLevelDestination.Home, currentDestination())
        card(1).assertIsFocused()
        assertNear(72.dp, panel().bounds().width, "still collapsed")
        TopLevelDestination.entries.forEach { item(it).assertExists() }
    }
}
