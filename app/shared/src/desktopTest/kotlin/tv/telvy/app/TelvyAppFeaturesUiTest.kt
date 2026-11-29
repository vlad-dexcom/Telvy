package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.koin.dsl.module
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.SearchResult
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** features-public PR-B in the app: real Home/Search destinations (AC-23) and card navigation per device (AC-51). */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
class TelvyAppFeaturesUiTest : TelvyAppUiTest() {
    private val previousLocale = Locale.getDefault()
    private val video = Video(
        id = VideoId("aaaaaaaaaaa"),
        title = "Trending clip",
        channel = ChannelRef(ChannelId("UC" + "c".repeat(22)), "Channel"),
        duration = null,
        viewCount = null,
        publishedAt = null,
        thumbnails = emptyList(),
        isLive = false,
    )
    private val source = FakeYouTubeSource().apply {
        trendingResult = AppResult.Success(Page(listOf(video), next = null))
        searchResult = AppResult.Success(SearchResult(listOf(ContentItem.VideoItem(video)), null, null, false))
        searchSuggestionsResult = AppResult.Success(emptyList())
    }

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previousLocale)

    private fun startWithSource() = start(module { single<YouTubeSource> { source } })

    /** The app's destinations plus stand-ins for the routes PR-C registers. */
    private fun ComposeUiTest.appWithDetailRoutes(deviceType: DeviceType, width: Dp, height: Dp) {
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(width, height)) {
                TelvyAppContent(Modifier, deviceType, nav) {
                    appDestinations(nav)
                    composable<VideoRoute> { BasicText("video") }
                    composable<PlayerRoute> { BasicText("player") }
                }
            }
        }
        waitForIdle()
    }

    private val card = hasContentDescription("Trending clip", substring = true)

    private fun ComposeUiTest.awaitCard() {
        waitUntil { onAllNodes(card).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
    }

    private fun ComposeUiTest.clickCard() {
        onAllNodes(hasContentDescription("Trending clip", substring = true)).onFirst()
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    private fun ComposeUiTest.stack(): List<String> = runOnIdle {
        nav.currentBackStack.value.mapNotNull { entry ->
            val destination = entry.destination
            when {
                destination.hasRoute<HomeRoute>() -> "Home"
                destination.hasRoute<SearchRoute>() -> "Search"
                destination.hasRoute<VideoRoute>() -> "Video"
                destination.hasRoute<PlayerRoute>() -> "Player"
                else -> null
            }
        }
    }

    /** AC-23: Home and Search are the real screens (trending rows, the query field), not placeholders. */
    @Test
    fun ac23HomeAndSearchAreRealScreens() = runComposeUiTest {
        startWithSource()
        app(DeviceType.Desktop, 1280.dp, 800.dp)
        awaitCard()
        onNode(hasText("Live")).assertExists()
        assertEquals(TopLevelDestination.Home, currentDestination())
        item(TopLevelDestination.Search).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        onNode(hasContentDescription("Search query")).assertExists()
    }

    /** AC-23: until PR-C registers VideoRoute/PlayerRoute, card callbacks are no-ops (no crash, no navigation). */
    @Test
    fun ac23CardCallbacksAreNoOpsWithoutDetailRoutes() = runComposeUiTest {
        startWithSource()
        app(DeviceType.Tv, 1920.dp, 1080.dp)
        awaitCard()
        clickCard()
        assertEquals(listOf("Home"), stack())
    }

    /** AC-51 (TV): Enter on a Home card opens PlayerRoute directly, with no VideoRoute on the stack. */
    @Test
    fun ac51TvHomeCardOpensPlayer() = runComposeUiTest {
        startWithSource()
        appWithDetailRoutes(DeviceType.Tv, 1920.dp, 1080.dp)
        awaitCard()
        onAllNodes(hasContentDescription("Trending clip", substring = true)).onFirst().assertIsFocused()
        press(Key.Enter)
        assertEquals(listOf("Home", "Player"), stack())
    }

    /** AC-51 (Phone and Desktop): a Home card opens VideoRoute. */
    @Test
    fun ac51PhoneAndDesktopHomeCardOpensDetails() = runComposeUiTest {
        startWithSource()
        appWithDetailRoutes(DeviceType.Phone, 360.dp, 640.dp)
        awaitCard()
        clickCard()
        assertEquals(listOf("Home", "Video"), stack())
    }

    /** AC-51: the same rules hold for search results (TV → player). */
    @Test
    fun ac51TvSearchResultOpensPlayer() = runComposeUiTest {
        startWithSource()
        appWithDetailRoutes(DeviceType.Tv, 1920.dp, 1080.dp)
        runOnIdle { nav.navigate(SearchRoute) }
        waitForIdle()
        onNode(hasContentDescription("Search query")).performTextInput("clip")
        press(Key.Enter)
        awaitCard()
        clickCard()
        assertEquals(listOf("Home", "Search", "Player"), stack())
        assertFalse(stack().contains("Video"))
    }

    /** AC-51: Desktop search results open VideoRoute. */
    @Test
    fun ac51DesktopSearchResultOpensDetails() = runComposeUiTest {
        startWithSource()
        appWithDetailRoutes(DeviceType.Desktop, 1280.dp, 800.dp)
        runOnIdle { nav.navigate(SearchRoute) }
        waitForIdle()
        onNode(hasContentDescription("Search query")).performTextInput("clip")
        press(Key.Enter)
        awaitCard()
        clickCard()
        assertEquals(listOf("Home", "Search", "Video"), stack())
    }
}
