package tv.telvy.feature.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.TrendingCategory
import tv.telvy.data.youtube.api.TrendingCategory.Live
import tv.telvy.data.youtube.api.TrendingCategory.Music
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
class HomeScreenTest {
    private val previous = Locale.getDefault()
    private val source = TrendingSource().apply {
        first[Live] = page(1..5, "l")
        first[Music] = page(1..5, "m")
    }
    private val opened = mutableListOf<VideoId>()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun ComposeUiTest.home(
        deviceType: DeviceType,
        width: Int,
        height: Int,
        awaitCards: Boolean = true,
        overscan: Dp = 0.dp,
    ) {
        // AC-14: the public Home as a guest; the personal API is never called.
        val viewModel = HomeViewModel(source, auth = { TestAuthRepository() }, youtube = { error("guest") })
        setContent {
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                TelvyRoot(deviceType = deviceType) {
                    HomeScreen(
                        viewModel,
                        modifier = Modifier.padding(overscan),
                        onOpenVideo = { opened += it },
                        onOpenChannel = { error("no channels") },
                        onOpenPlaylist = { error("no playlists") },
                        onSignIn = { error("no sign-in") },
                    )
                }
            }
        }
        if (awaitCards) waitUntil { exists(HomeTags.card(video(1, "l").id)) }
        waitForIdle()
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.card(n: Int, prefix: String) = onNodeWithTag(HomeTags.card(video(n, prefix).id))

    private fun inRow(category: TrendingCategory) = hasAnyAncestor(hasTestTag(HomeTags.row(category)))

    /**
     * AC-15 (TV, amended by tv-home-hero AC-8): titled rows, initial focus on the hero's Play, Down to the first card
     * of the first row, D-pad between cards/rows, Enter opens.
     */
    @Test
    fun ac15TvRowsFocusAndOpen() = runComposeUiTest {
        home(DeviceType.Tv, 1920, 1080)
        onNode(hasText("Live") and inRow(Live)).assertExists()
        onNode(hasText("Music") and inRow(Music)).assertExists()
        onNodeWithTag(HomeTags.HERO_PLAY).assertIsFocused()
        press(Key.DirectionDown)
        card(1, "l").assertIsFocused()

        press(Key.DirectionRight)
        card(2, "l").assertIsFocused()
        press(Key.DirectionLeft)
        card(1, "l").assertIsFocused()
        press(Key.DirectionDown)
        card(1, "m").assertIsFocused()
        press(Key.DirectionRight)
        card(2, "m").assertIsFocused()

        press(Key.Enter)
        assertEquals(listOf(video(2, "m").id), opened)
    }

    /**
     * designsystem-v2 AC-26 (Home layout, TV): the focused first card of the first row in the LazyColumn of
     * ContentRows shows `focusRing` pixels on all four sides, also after moving down a row; the first row and card
     * stay at the list's top-left (v1 positions: `focusBleed` + `contentPadding` move nothing).
     */
    @Test
    fun designsystemV2Ac26HomeFirstRowRingIsNotClipped() = runComposeUiTest {
        // Fits the test window, so the whole layout is captured; the app shell's TV overscan around the screen.
        home(DeviceType.Tv, 960, 540, overscan = 48.dp)
        val list = onNodeWithTag(HomeTags.LIST).getBoundsInRoot()
        // tv-home-hero: the hero is the list's first item; the rows follow it.
        assertEquals(list.top, onNodeWithTag(HomeTags.HERO).getBoundsInRoot().top)
        press(Key.DirectionDown)
        assertEquals(list.left, card(1, "l").getBoundsInRoot().left)
        card(1, "l").assertIsFocused()
        assertEquals(listOf(true, true, true, true), ringSides(HomeTags.card(video(1, "l").id)))
        press(Key.DirectionDown)
        card(1, "m").assertIsFocused()
        assertEquals(listOf(true, true, true, true), ringSides(HomeTags.card(video(1, "m").id)))
    }

    /** Whether `focusRing` pixels lie within FocusBleed outside the middle of the top, bottom, left, right sides. */
    private fun ComposeUiTest.ringSides(tag: String): List<Boolean> {
        val ring = darkTelvyColors().focusRing
        val map = onRoot().captureToImage().toPixelMap()
        val root = onRoot().getBoundsInRoot()
        val scale = map.width / (root.right - root.left).value
        val b = onNodeWithTag(tag).getBoundsInRoot()
        fun px(v: Dp) = (v.value * scale).toInt()
        val l = px(b.left)
        val t = px(b.top)
        val r = px(b.right)
        val bo = px(b.bottom)
        val band = px(FocusBleed)
        val cx = (l + r) / 2
        val cy = (t + bo) / 2
        fun any(points: List<Pair<Int, Int>>) =
            points.any { (x, y) -> x in 0 until map.width && y in 0 until map.height && map[x, y] == ring }
        return listOf(
            any((1..band).map { cx to t - it }),
            any((0 until band).map { cx to bo + it }),
            any((1..band).map { l - it to cy }),
            any((0 until band).map { r + it to cy }),
        )
    }

    /** AC-15 / AC-49: Phone and Desktop show the same rows, without overscan padding; phones get no initial focus. */
    @Test
    fun ac15PhoneRowsWithoutOverscan() = runComposeUiTest {
        home(DeviceType.Phone, 360, 640)
        onNode(hasText("Live") and inRow(Live)).assertExists()
        assertEquals(onNodeWithTag(HomeTags.LIST).getBoundsInRoot().left, card(1, "l").getBoundsInRoot().left)
        card(1, "l").assertIsNotFocused()
    }

    /** AC-15 / AC-49 (Desktop; initial focus on the hero's Play, tv-home-hero AC-8). */
    @Test
    fun ac15DesktopRowsWithoutOverscan() = runComposeUiTest {
        home(DeviceType.Desktop, 1280, 800)
        onNode(hasText("Music") and inRow(Music)).assertExists()
        assertEquals(onNodeWithTag(HomeTags.LIST).getBoundsInRoot().left, card(1, "l").getBoundsInRoot().left)
        onNodeWithTag(HomeTags.HERO_PLAY).assertIsFocused()
    }

    /** AC-16: the last 3 cards of a row being visible requests the next page exactly once. */
    @Test
    fun ac16NextPageRequestedOnce() = runComposeUiTest {
        source.first[Live] = page(1..5, "l", next = "more")
        source.more[Live] = page(6..20, "l", next = "again")
        home(DeviceType.Tv, 1920, 1080)
        waitUntil { exists(HomeTags.card(video(6, "l").id)) }
        waitForIdle()
        assertEquals(1, source.trendingCalls.count { it == "Live:more" })
    }

    /** AC-16: a row shows an inline loading item while its page loads and an inline error item with Retry. */
    @Test
    fun ac16InlineLoadingAndError() = runComposeUiTest {
        val gate = CompletableDeferred<Unit>()
        source.gates[Music] = gate
        source.first[Live] = page(1..5, "l", next = "more")
        source.more[Live] = AppResult.Failure(AppError.Network("offline"))
        home(DeviceType.Tv, 1920, 1080)
        waitUntil { onAllNodes(hasText("Retry") and inRow(Live)).fetchSemanticsNodes().isNotEmpty() }
        onNode(hasText("No connection. Check your network and try again.") and inRow(Live)).assertExists()
        // cards-and-rows-restyle AC-15: the loading item is a skeleton (progress node), not a "Loading…" text.
        onNode(hasContentDescription("Loading…") and inRow(Music)).assertExists()

        source.more[Live] = page(6..7, "l")
        // The status item is small at test density; trigger the button's click action directly.
        onNode(hasText("Retry") and inRow(Live)).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { exists(HomeTags.card(video(7, "l").id)) }
        gate.complete(Unit)
        waitUntil { exists(HomeTags.card(video(1, "m").id)) }
    }

    /** AC-14a (UI): categories without videos get no row; when none is left, an empty state offers Refresh. */
    @Test
    fun ac14aHiddenRowsAndEmptyState() = runComposeUiTest {
        source.first[Music] = page(IntRange.EMPTY)
        source.first[TrendingCategory.Gaming] = page(1..3, "g")
        home(DeviceType.Desktop, 1280, 800)
        waitUntil { !exists(HomeTags.row(Music)) }
        onNodeWithTag(HomeTags.row(Live)).assertExists()
        onNodeWithTag(HomeTags.row(TrendingCategory.Gaming)).assertExists()
    }

    /** AC-14a (UI, review): while other rows are visible, the Refresh action re-checks a hidden category. */
    @Test
    fun ac14aRefreshActionRestoresHiddenRowWhileOthersAreVisible() = runComposeUiTest {
        source.first[Live] = AppResult.Failure(AppError.Parsing("cannot parse"))
        home(DeviceType.Desktop, 1280, 800, awaitCards = false)
        waitUntil { exists(HomeTags.card(video(1, "m").id)) }
        onNodeWithTag(HomeTags.row(Live)).assertDoesNotExist()

        source.first[Live] = page(1..5, "l")
        onNodeWithTag(HomeTags.REFRESH).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { exists(HomeTags.card(video(1, "l").id)) }
        onNode(hasText("Live") and inRow(Live)).assertExists()
    }

    /** AC-14a (UI): with every category empty the screen shows the empty state; Refresh re-checks them. */
    @Test
    fun ac14aEmptyStateRefreshes() = runComposeUiTest {
        source.first.clear()
        home(DeviceType.Desktop, 1280, 800, awaitCards = false)
        waitUntil { exists(HomeTags.EMPTY) }
        onNode(hasText("Nothing to show right now.")).assertExists()

        source.first[Live] = page(1..5, "l")
        onNode(hasText("Refresh")).performClick()
        waitUntil { exists(HomeTags.card(video(1, "l").id)) }
        onNodeWithTag(HomeTags.EMPTY).assertDoesNotExist()
    }

    /** AC-14b (UI): an empty Music chart shows the "popular music" search videos in the Music row, in its place. */
    @Test
    fun ac14bMusicRowFromSearch() = runComposeUiTest {
        source.first[Music] = page(IntRange.EMPTY)
        source.searchFirst["popular music"] = searchPage(1..3, "s")
        home(DeviceType.Tv, 1920, 1080)
        waitUntil { exists(HomeTags.card(video(1, "s").id)) }
        onNode(hasText("Music") and inRow(Music)).assertExists()
        onNode(hasTestTag(HomeTags.card(video(1, "s").id)) and inRow(Music)).assertExists()
        assertEquals(1, source.searchCalls.count { it == "popular music:Videos:first" })
        press(Key.DirectionDown)
        card(1, "l").assertIsFocused()
        press(Key.DirectionDown)
        card(1, "s").assertIsFocused()
    }

    /** AC-14b: the default fallback queries are localized resources; Live has none. */
    @Test
    fun ac14bDefaultQueriesAreLocalized() = runBlocking {
        assertEquals("popular music", localizedFallbackQuery(Music))
        assertEquals(null, localizedFallbackQuery(Live))
        Locale.setDefault(Locale.forLanguageTag("ru"))
        assertEquals("популярная музыка", localizedFallbackQuery(Music))
        assertEquals("подкаст полный выпуск", localizedFallbackQuery(TrendingCategory.Podcasts))
    }
}
