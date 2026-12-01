package tv.telvy.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import tv.telvy.core.common.AppError
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.designsystem.adaptive.AdaptiveInfo
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyCard
import tv.telvy.core.designsystem.theme.TelvyRoot
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** cards-and-rows-restyle AC-11…AC-13, AC-15…AC-20, AC-25: section header, rows, grids, skeletons, focus. */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions", "LargeClass") // One test per acceptance criterion, plus helpers.
class RowsRestyleTest {
    private val previous = Locale.getDefault()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    private val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun ComposeUiTest.focusedTag(): String? =
        onAllNodes(isFocused()).fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(SemanticsProperties.TestTag)

    private fun ComposeUiTest.progressNodes(): Int = onAllNodes(hasProgress).fetchSemanticsNodes().size

    private fun info(device: DeviceType) = AdaptiveInfo.of(device, 1000.dp, 800.dp)

    // --- AC-11: section header ---

    /**
     * cards-and-rows-restyle AC-11: heading title, 1 line + ellipsis for a 200-char ru title; "All" (Role.Button,
     * action_show_all) on Phone/Desktop clicked by touch and Enter; no focusable without onShowAll or on TV;
     * equal height with and without "All".
     */
    @Test
    fun ac11SectionHeader() {
        val ruTitle = "Рекомендованные видео ".repeat(10).take(200)
        for (device in listOf(DeviceType.Phone, DeviceType.Desktop, DeviceType.Tv)) {
            runComposeUiTest {
                var clicks = 0
                screen(device) {
                    Column {
                        SectionHeader(ruTitle, Modifier.testTag("with"), onShowAll = { clicks++ })
                        SectionHeader(ruTitle, Modifier.testTag("without"))
                    }
                }
                val title = onAllNodes(isHeading and hasText(ruTitle), useUnmergedTree = true)
                assertEquals(2, title.fetchSemanticsNodes().size, "$device headings")
                val layout = title[0].textLayout()
                assertEquals(1, layout.lineCount, "$device title lines")
                assertTrue(layout.hasVisualOverflow, "$device ellipsis")
                val with = onNodeWithTag("with").bounds()
                val without = onNodeWithTag("without").bounds()
                assertEquals((with.bottom - with.top).value, (without.bottom - without.top).value, 0.01f, "R4 $device")
                val inWithout = hasAnyAncestor(hasTestTag("without"))
                assertEquals(0, onAllNodes(isFocusable and inWithout, true).fetchSemanticsNodes().size)
                val all = onNode(hasText("All") and isButton and hasAnyAncestor(hasTestTag("with")))
                if (device == DeviceType.Tv) {
                    all.assertDoesNotExist()
                    assertEquals(0, onAllNodes(isFocusable, true).fetchSemanticsNodes().size, "TV header")
                } else {
                    all.performClick()
                    waitForIdle()
                    all.requestFocus()
                    press(Key.Enter)
                    assertEquals(2, clicks, "$device All clicks")
                }
            }
        }
    }

    // --- AC-12: TV "All" tile ---

    /**
     * cards-and-rows-restyle AC-12: on TV Up/Down between rows move card-to-card (never to a header); Right from the
     * last item focuses the "All" tile (SkeletonCard bounds, description "All, <title>"); Enter calls onShowAll once.
     */
    // Window sized to fit both rows and the size reference without scrolling: TV rows are 40dp taller since
    // designsystem-v2 PR-D3 (cards-and-rows-restyle R4a), and at 900dp focusing row 2 scrolled the reference off.
    @Test
    fun ac12TvShowAllTile() = runDesktopComposeUiTest(1400, 1100) {
        var showAll = 0
        screen(DeviceType.Tv, 1400.dp, 1100.dp) {
            LazyColumn {
                items(2) { row ->
                    ContentRow(
                        "Row ${row + 1}",
                        pagedOf(3),
                        key = { it.id },
                        onLoadMore = {},
                        onRetry = {},
                        onShowAll = if (row == 1) ({ showAll++ }) else null,
                    ) { VideoCard(it, onClick = {}, modifier = Modifier.testTag("r$row-${it.id.value.last()}")) }
                }
                item { SkeletonCard(CardKind.Video, Modifier.width(240.dp).testTag("ref")) }
            }
        }
        onNodeWithTag("r0-1").requestFocus()
        press(Key.DirectionDown)
        assertTrue(focusedTag().orEmpty().startsWith("r1-"), "Down lands on a row-2 card: ${focusedTag()}")
        press(Key.DirectionUp)
        assertTrue(focusedTag().orEmpty().startsWith("r0-"), "Up lands on a row-1 card: ${focusedTag()}")
        onNodeWithTag("r1-2").requestFocus()
        press(Key.DirectionRight)
        val tile = onNode(hasContentDescription("All, Row 2"))
        tile.assertIsFocused().assert(isButton)
        val ref = onNodeWithTag("ref").bounds()
        val bounds = tile.bounds()
        assertEquals((ref.right - ref.left).value, (bounds.right - bounds.left).value, 0.01f)
        assertEquals((ref.bottom - ref.top).value, (bounds.bottom - bounds.top).value, 0.01f)
        press(Key.Enter)
        assertEquals(1, showAll)
    }

    // --- AC-13: gutters ---

    /** cards-and-rows-restyle AC-13: row and grid spacing = 12 / 24 / 40dp for Phone / Desktop / Tv. */
    @Test
    fun ac13GuttersPerDevice() {
        val expected = mapOf(DeviceType.Phone to 12f, DeviceType.Desktop to 24f, DeviceType.Tv to 40f)
        val items = PagedList((0 until 12).map { "c$it" }, isLoading = false, error = null, endReached = true)
        expected.forEach { (device, gutter) ->
            runComposeUiTest {
                screen(device, 1000.dp, 900.dp) {
                    Column {
                        ContentRow("Row", items, key = { it }, onLoadMore = {}, onRetry = {}) {
                            TelvyCard(
                                onClick = {},
                                modifier = Modifier.fillMaxWidth().height(80.dp).testTag("row-$it")
                            ) { BasicText(it) }
                        }
                        ContentGrid(items, key = { it }, onLoadMore = {}, onRetry = {}) {
                            TelvyCard(
                                onClick = {},
                                modifier = Modifier.fillMaxWidth().height(80.dp).testTag("grid-$it")
                            ) {
                                BasicText(it)
                            }
                        }
                    }
                }
                val r0 = onNodeWithTag("row-c0").bounds()
                val r1 = onNodeWithTag("row-c1").bounds()
                assertEquals(gutter, (r1.left - r0.right).value, 0.5f, "$device row gutter")
                val g0 = onNodeWithTag("grid-c0").bounds()
                val g1 = onNodeWithTag("grid-c1").bounds()
                assertEquals(gutter, (g1.left - g0.right).value, 0.5f, "$device grid horizontal gutter")
                val columns = info(device).gridColumns(1000.dp)
                val below = onNodeWithTag("grid-c$columns").bounds()
                assertEquals(gutter, (below.top - g0.bottom).value, 0.5f, "$device grid vertical gutter")
            }
        }
    }

    // --- AC-15 / AC-16: skeleton semantics, static ---

    /**
     * cards-and-rows-restyle AC-15: SkeletonCard is an indeterminate progress node with the state_loading description,
     * not focusable; SkeletonRow and loading rows/grids (first and next page) expose exactly one progress node; no
     * "Loading…" text in rows or grids.
     */
    @Test
    fun ac15SkeletonSemantics() {
        runComposeUiTest {
            screen(DeviceType.Phone) { SkeletonCard(modifier = Modifier.width(160.dp).testTag("skeleton")) }
            onNodeWithTag("skeleton")
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.ProgressBarRangeInfo,
                        ProgressBarRangeInfo.Indeterminate
                    )
                )
                .assert(hasContentDescription("Loading…"))
                .assert(!isFocusable)
        }
        runComposeUiTest {
            screen(DeviceType.Tv) { SkeletonRow(CardKind.Channel) }
            assertEquals(1, progressNodes(), "SkeletonRow")
        }
        listOf(0, 4).forEach { loaded ->
            runComposeUiTest {
                screen(DeviceType.Desktop) {
                    ContentRow("Row", pagedOf(loaded, loading = true), key = { it.id }, onLoadMore = {}, onRetry = {}) {
                        VideoCard(it, onClick = {})
                    }
                }
                assertEquals(1, progressNodes(), "row with $loaded items")
                onAllNodes(hasText("Loading…"), true).assertCountEquals(0)
            }
            runComposeUiTest {
                screen(DeviceType.Desktop) {
                    ContentGrid(pagedOf(loaded, loading = true), key = { it.id }, onLoadMore = {}, onRetry = {}) {
                        VideoCard(it, onClick = {})
                    }
                }
                assertEquals(1, progressNodes(), "grid with $loaded items")
                onAllNodes(hasText("Loading…"), true).assertCountEquals(0)
            }
        }
    }

    /** cards-and-rows-restyle AC-16: a loading row renders identical frames 1s apart and lets waitForIdle return. */
    @Test
    fun ac16SkeletonsAreStatic() {
        listOf(DeviceType.Tv, DeviceType.Phone).forEach { device ->
            runComposeUiTest {
                mainClock.autoAdvance = true
                screen(device) {
                    ContentRow("Row", pagedOf(0, loading = true), key = { it.id }, onLoadMore = {}, onRetry = {}) {
                        VideoCard(it, onClick = {})
                    }
                }
                val first = onRoot().captureToImage()
                mainClock.advanceTimeBy(1_000)
                waitForIdle()
                assertTrue(first.samePixels(onRoot().captureToImage()), "$device frames differ")
            }
        }
    }

    // --- AC-17 / AC-18: first and next page ---

    /**
     * cards-and-rows-restyle AC-17: the first page shows skeletons in minCardWidth slots spaced by gutter across the
     * viewport; the loaded cards take exactly those slots and the row height does not change.
     */
    @Test
    fun ac17FirstLoadSkeletonsBecomeCards() = runComposeUiTest {
        var state by mutableStateOf(pagedOf(0, loading = true))
        screen(DeviceType.Phone, 360.dp, 800.dp) {
            ContentRow(
                "Row",
                state,
                key = { it.id },
                onLoadMore = {},
                onRetry = {},
                modifier = Modifier.testTag("row")
            ) {
                VideoCard(it, onClick = {}, modifier = Modifier.testTag("v${it.id.value.last()}"))
            }
        }
        val phone = AdaptiveInfo.of(DeviceType.Phone, 360.dp, 800.dp)
        val first = onNode(hasProgress).bounds()
        val rowBefore = onNodeWithTag("row").bounds()
        assertEquals(phone.minCardWidth.value, (first.right - first.left).value, 0.01f)
        val px = Pixels(this)
        val slot = phone.minCardWidth + phone.gutter
        // Thumbnail blocks of every slot whose start is inside the 360dp viewport; background in the gutters.
        var x = first.left
        while (x < 360.dp) {
            assertTrue(px[x + 20.dp, first.top + 20.dp].near(Colors.surfaceVariant), "skeleton at $x")
            if (x + phone.minCardWidth + phone.gutter / 2 < 360.dp) {
                assertTrue(px[x + phone.minCardWidth + phone.gutter / 2, first.top + 20.dp].near(Colors.background))
            }
            x += slot
        }
        state = pagedOf(5)
        waitForIdle()
        for (i in 0..1) {
            val card = onNodeWithTag("v$i").bounds()
            assertEquals((first.left + slot * i).value, card.left.value, 0.5f, "card $i x")
            assertEquals(first.top.value, card.top.value, 0.5f, "card $i y")
            assertEquals((first.bottom - first.top).value, (card.bottom - card.top).value, 0.01f, "card $i height")
        }
        val rowAfter = onNodeWithTag("row").bounds()
        assertEquals((rowBefore.bottom - rowBefore.top).value, (rowAfter.bottom - rowAfter.top).value, 0.01f)
    }

    /**
     * cards-and-rows-restyle AC-18: next page = one trailing skeleton in a row and one line of `columns` skeletons in
     * a grid; onLoadMore is not called while loading.
     */
    @Test
    fun ac18NextPageSkeletons() {
        var loadMore = 0
        runComposeUiTest {
            screen(DeviceType.Desktop, 1400.dp, 800.dp) {
                ContentRow(
                    "Row",
                    pagedOf(3, loading = true),
                    key = { it.id },
                    onLoadMore = { loadMore++ },
                    onRetry = {}
                ) {
                    VideoCard(it, onClick = {}, modifier = Modifier.testTag("v${it.id.value.last()}"))
                }
            }
            val last = onNodeWithTag("v2").bounds()
            val skeleton = onNode(hasProgress).bounds()
            val gutter = info(DeviceType.Desktop).gutter
            assertEquals((last.right + gutter).value, skeleton.left.value, 0.5f, "trailing skeleton")
            val px = Pixels(this)
            assertTrue(px[skeleton.right + gutter + 20.dp, skeleton.top + 20.dp].near(Colors.background), "only one")
        }
        runComposeUiTest {
            screen(DeviceType.Desktop, 1000.dp, 900.dp) {
                ContentGrid(
                    PagedList((0 until 4).map { "c$it" }, isLoading = true, error = null, endReached = false),
                    key = { it },
                    onLoadMore = { loadMore++ },
                    onRetry = {},
                ) {
                    TelvyCard(
                        onClick = {},
                        modifier = Modifier.fillMaxWidth().height(80.dp).testTag(it)
                    ) { BasicText(it) }
                }
            }
            val columns = info(DeviceType.Desktop).gridColumns(1000.dp)
            assertEquals(4, columns)
            val first = onNode(hasProgress).bounds()
            val item0 = onNodeWithTag("c0").bounds()
            assertEquals(item0.left.value, first.left.value, 0.5f, "skeleton line starts a new line")
            val px = Pixels(this)
            for (c in 0 until columns) {
                val cell = onNodeWithTag("c$c").bounds()
                assertTrue(px[cell.left + 20.dp, first.top + 20.dp].near(Colors.surfaceVariant), "skeleton cell $c")
            }
            val gutter = info(DeviceType.Desktop).gutter
            assertTrue(px[item0.left + 20.dp, first.bottom + gutter + 20.dp].near(Colors.background), "one line only")
        }
        assertEquals(0, loadMore)
    }

    // --- AC-19: focus with skeletons ---

    private fun ComposeUiTest.twoRows(second: () -> PagedList<tv.telvy.core.model.Video>) {
        screen(DeviceType.Tv, 1400.dp, 900.dp) {
            LazyColumn {
                items(2) { row ->
                    ContentRow(
                        "Row $row",
                        if (row == 0) pagedOf(5) else second(),
                        key = { it.id },
                        onLoadMore = {},
                        onRetry = {},
                    ) { VideoCard(it, onClick = {}, modifier = Modifier.testTag("r$row-${it.id.value.last()}")) }
                }
            }
        }
    }

    /**
     * cards-and-rows-restyle AC-19: a row of skeletons is skipped by D-pad; once loaded, Down from row 1 reaches the
     * same card as in a layout loaded from the start, and row 1's focused card does not move.
     */
    @Test
    fun ac19FocusWithSkeletons() {
        var control: String? = null
        runComposeUiTest {
            twoRows { pagedOf(5) }
            onNodeWithTag("r0-2").requestFocus()
            press(Key.DirectionDown)
            control = focusedTag()
        }
        assertEquals("r1-2", control, "nearest horizontal centre")
        runComposeUiTest {
            var second by mutableStateOf(pagedOf(0, loading = true))
            twoRows { second }
            onNodeWithTag("r0-2").requestFocus()
            press(Key.DirectionDown)
            onNodeWithTag("r0-2").assertIsFocused()
            val before = onNodeWithTag("r0-2").bounds()
            second = pagedOf(5)
            waitForIdle()
            assertEquals(before, onNodeWithTag("r0-2").bounds(), "row 1 does not move")
            press(Key.DirectionDown)
            assertEquals(control, focusedTag())
        }
    }

    // --- AC-20: inline error ---

    /**
     * cards-and-rows-restyle AC-20: the inline error sits in a SkeletonCard-sized slot, its message has ≤ 2 lines,
     * Retry is focusable and calls onRetry; non-retryable errors show no Retry.
     */
    @Test
    fun ac20InlineErrorInCardSlot() {
        for (device in listOf(DeviceType.Phone, DeviceType.Tv)) {
            runComposeUiTest {
                var retries = 0
                var error by mutableStateOf<AppError>(AppError.Network("offline"))
                screen(device, 1000.dp, 900.dp) {
                    Column {
                        ContentRow(
                            "Row",
                            PagedList(emptyList<String>(), isLoading = false, error = error, endReached = false),
                            key = { it },
                            onLoadMore = {},
                            onRetry = { retries++ },
                            modifier = Modifier.testTag("error"),
                        ) {}
                        ContentRow(
                            "Row",
                            pagedOf(0, loading = true),
                            key = { it.id },
                            {},
                            {},
                            Modifier.testTag("loading")
                        ) {}
                    }
                }
                val errorRow = onNodeWithTag("error").bounds()
                val loadingRow = onNodeWithTag("loading").bounds()
                assertEquals((loadingRow.bottom - loadingRow.top).value, (errorRow.bottom - errorRow.top).value, 0.01f)
                val slot = onNode(hasProgress).bounds()
                val text = textNode("No connection. Check your network and try again.")
                assertTrue(text.textLayout().lineCount <= 2, "$device message lines")
                val retry = onNode(hasText("Retry") and isButton)
                listOf(text.bounds(), retry.bounds()).forEach {
                    assertTrue(it.left >= errorRow.left + slot.left - loadingRow.left - 0.5.dp, "$device in slot")
                    assertTrue(it.right <= errorRow.left + (slot.right - loadingRow.left) + 0.5.dp, "$device in slot")
                    assertTrue(it.bottom <= errorRow.bottom + 0.5.dp, "$device in slot")
                }
                retry.assert(isFocusable)
                retry.requestFocus()
                press(Key.Enter)
                assertEquals(1, retries, "$device retry")
                error = AppError.Unavailable(UnavailableReason.Private, "private")
                waitForIdle()
                onNode(hasText("Retry")).assertDoesNotExist()
            }
        }
    }

    // --- AC-25: focus restore with the "All" tile ---

    private lateinit var nav: NavHostController

    /**
     * cards-and-rows-restyle AC-25: features-public AC-10's back-navigation restore also works when row 1 has
     * onShowAll on TV and the focused item is the "All" tile.
     */
    @Test
    fun ac25RestoreFocusOnShowAllTile() = runComposeUiTest {
        val items = PagedList((0 until 4).map { "item$it" }, isLoading = false, error = null, endReached = true)
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(1000.dp, 700.dp)) {
                TelvyRoot(deviceType = DeviceType.Tv) {
                    NavHost(nav, startDestination = "list") {
                        composable("list") {
                            Column {
                                listOf("r1", "r2").forEach { row ->
                                    ContentRow(
                                        row,
                                        items,
                                        key = { it },
                                        onLoadMore = {},
                                        onRetry = {},
                                        onShowAll = if (row == "r1") ({ nav.navigate("detail") }) else null,
                                    ) { item ->
                                        TelvyCard(onClick = {}, modifier = Modifier.testTag("$row-$item")) {
                                            BasicText(item)
                                        }
                                    }
                                }
                            }
                        }
                        composable("detail") { BasicText("detail") }
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("r1-item3").requestFocus()
        press(Key.DirectionRight)
        val tile = onNode(hasContentDescription("All, r1"))
        tile.assertIsFocused()
        val left = tile.bounds().left
        press(Key.Enter)
        waitUntil { runOnIdle { nav.currentDestination?.route } == "detail" }
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        waitUntil { runCatching { onNode(hasContentDescription("All, r1")).assertIsFocused() }.isSuccess }
        assertEquals(left, onNode(hasContentDescription("All, r1")).bounds().left)
        assertFalse(onNodeWithTag("r2-item0").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused)!!)
    }
}
