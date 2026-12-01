package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.Account
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HomeFeed
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PlaybackHistory
import tv.telvy.data.youtube.api.TrendingCategory
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.api.WatchProgress
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import tv.telvy.data.youtube.testing.FakePlaybackHistory
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.player.PlaybackDefaults
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.player.api.FrameRateController
import tv.telvy.player.api.NoOpFrameRateController
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.ui.ScaleMode
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import tv.telvy.player.testing.FakePlayerController
import tv.telvy.player.testing.PlayerFixtures
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** tv-home-hero in TelvyApp with fakes: navigation (AC-10), focus restore (AC-11), overscan (AC-17), entry (AC-20a). */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance-criterion aspect, plus helpers.
class TelvyAppHeroUiTest : TelvyAppUiTest() {
    private val previousLocale = Locale.getDefault()
    private val controllers = mutableListOf<FakePlayerController>()
    private val videos = (1..6).map { n ->
        Video(
            VideoId(PlayerFixtures.videoId.value.dropLast(1) + n),
            "Hero clip $n",
            ChannelRef(ChannelId("UC" + "c".repeat(22)), "Channel"),
            10.minutes,
            1,
            null,
            emptyList(),
            isLive = false,
        )
    }
    private val featured = videos.first()
    private val videoEntries = videos.map { FeedEntry(ContentItem.VideoItem(it)) }

    /** Every category answers the same page (two rows of [videos] on Home). */
    private val source = FakeYouTubeSource().apply {
        trendingResult = AppResult.Success(Page(videos, next = null))
        streamsResult = AppResult.Success(PlayerFixtures.streamInfo())
        relatedResult = AppResult.Success(emptyList())
        videoDetailsResult = AppResult.Success(
            VideoDetails(featured, "", null, null, emptyList(), null, emptyList(), isUpcoming = false),
        )
    }
    private val engine = object : PlayerEngine {
        override fun createController(): PlayerController = FakePlayerController().also { controllers += it }

        override val surfaceRenderer: VideoSurfaceRenderer = object : VideoSurfaceRenderer {
            @androidx.compose.runtime.Composable
            override fun VideoSurface(controller: PlayerController, modifier: Modifier, scaleMode: ScaleMode) {
                Box(modifier)
            }
        }
        override val frameRateController: FrameRateController = NoOpFrameRateController
        override val defaults: PlaybackDefaults = PlaybackDefaults(allowSoftwareDecoding = true, preferHdr = false)
    }

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previousLocale)

    private fun ComposeUiTest.heroApp(deviceType: DeviceType, width: Dp, height: Dp, vararg extra: Module) {
        start(
            module {
                single<YouTubeSource> { source }
                single<PlayerEngine> { engine }
            },
            *extra,
        )
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(width, height)) {
                TelvyAppContent(Modifier, deviceType, nav) { appDestinations(nav) }
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag(PLAY)).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
    }

    private fun ComposeUiTest.stack(): List<String> = runOnIdle {
        nav.currentBackStack.value.mapNotNull { entry ->
            val d = entry.destination
            when {
                d.hasRoute<PlayerRoute>() ->
                    entry.toRoute<PlayerRoute>().let { "player:${it.videoId}@${it.startPositionMs}" }
                d.hasRoute<VideoRoute>() -> "video:" + entry.toRoute<VideoRoute>().videoId
                d.hasRoute<HomeRoute>() -> "home"
                else -> null
            }
        }
    }

    private fun ComposeUiTest.back() {
        runOnIdle { nav.popBackStack() }
        waitForIdle()
    }

    private fun card(row: TrendingCategory, n: Int) =
        hasTestTag("home_card_${videos[n - 1].id.value}") and
            androidx.compose.ui.test.hasAnyAncestor(hasTestTag("home_row_${row.name}"))

    // AC-10: navigation

    /** AC-10 (TV): Play pushes PlayerRoute at 0 (no VideoRoute); Details pushes VideoRoute; cards open the player. */
    @Test
    fun ac10TvPlayAndDetails() = runComposeUiTest {
        heroApp(DeviceType.Tv, 1920.dp, 1080.dp)
        onNodeWithTag(PLAY).assertIsFocused()
        press(Key.Enter)
        assertEquals(listOf("home", "player:${featured.id.value}@0"), stack())
        back()
        onNodeWithTag(DETAILS).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals(listOf("home", "video:${featured.id.value}"), stack())
        back()
        onNode(card(TrendingCategory.Live, 2)).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals(listOf("home", "player:${videos[1].id.value}@0"), stack())
    }

    /** AC-10 (Desktop): Play pushes PlayerRoute, Details VideoRoute, cards still VideoRoute. */
    @Test
    fun ac10DesktopPlayAndDetails() = runComposeUiTest {
        heroApp(DeviceType.Desktop, 1280.dp, 800.dp)
        onNodeWithTag(PLAY).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals(listOf("home", "player:${featured.id.value}@0"), stack())
        back()
        onNodeWithTag(DETAILS).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals(listOf("home", "video:${featured.id.value}"), stack())
        back()
        onNode(card(TrendingCategory.Live, 2)).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals(listOf("home", "video:${videos[1].id.value}"), stack())
    }

    /** AC-10: a ContinueWatching hero's Play resumes through PlaybackHistory (125 s), with no new argument. */
    @Test
    fun ac10ContinueWatchingResumes() = runComposeUiTest {
        val account = Account("0123456789abcdef0123456789abcdef", "Jane Doe", null, emptyList())
        val entry = FeedEntry(ContentItem.VideoItem(featured), WatchProgress(0.25f))
        val feed = HomeFeed(emptyList(), listOf(FeedSection("Recommended", listOf(entry), null)), null)
        heroApp(
            DeviceType.Tv,
            1920.dp,
            1080.dp,
            module {
                single<AuthRepository> { LoadedAuth(account) }
                single<AuthenticatedYouTube> {
                    FakeAuthenticatedYouTube().apply {
                        homeFeedResults = mapOf(HomeTopic.ForYou to AppResult.Success(feed))
                    }
                }
                single<PlaybackHistory> { FakePlaybackHistory(resume = mapOf(featured.id to 125.seconds)) }
                single { PlaybackHistoryLoader(null) { get<PlaybackHistory>() } }
            },
        )
        onNode(androidx.compose.ui.test.hasText("Resume"), useUnmergedTree = true).assertExists()
        press(Key.Enter)
        assertEquals(listOf("home", "player:${featured.id.value}@0"), stack())
        waitUntil(timeoutMillis = 5_000) { controllers.lastOrNull()?.commands?.any { it.startsWith("load(") } == true }
        waitForIdle()
        assertEquals(125.seconds, controllers.last().progress.value.position)
    }

    // AC-11: focus restore

    /** AC-11 (TV): Play, Details and a card of row 2 are focused again after Back; initial focus never re-runs. */
    @Test
    fun ac11FocusRestore() = runComposeUiTest {
        heroApp(DeviceType.Tv, 1920.dp, 1080.dp)
        press(Key.Enter)
        back()
        assertEquals(listOf("home"), stack())
        onNodeWithTag(PLAY).assertIsFocused()

        press(Key.DirectionRight)
        press(Key.Enter)
        assertEquals(listOf("home", "video:${featured.id.value}"), stack())
        press(Key.Back)
        assertEquals(listOf("home"), stack())
        val focused = onAllNodes(androidx.compose.ui.test.isFocused()).fetchSemanticsNodes().map { it.config }
        assertTrue(
            onAllNodes(hasTestTag(DETAILS) and androidx.compose.ui.test.isFocused()).fetchSemanticsNodes().isNotEmpty(),
            "$focused"
        )

        press(Key.DirectionDown)
        press(Key.DirectionDown)
        repeat(3) { press(Key.DirectionRight) }
        onNode(card(TrendingCategory.Music, 4)).assertIsFocused()
        val before = onNode(card(TrendingCategory.Music, 4)).getBoundsInRoot()
        press(Key.Enter)
        assertEquals(listOf("home", "player:${videos[3].id.value}@0"), stack())
        back()
        onNode(card(TrendingCategory.Music, 4)).assertIsFocused()
        assertEquals(before.left, onNode(card(TrendingCategory.Music, 4)).getBoundsInRoot().left)
    }

    // AC-17: overscan

    /** AC-17 (TV): Home fills the area under the overscan; its list (text, buttons, rows) sits inside 48/27 dp. */
    @Test
    fun ac17HomeAreaIncludesTheOverscan() = runComposeUiTest {
        heroApp(DeviceType.Tv, 960.dp, 540.dp)
        val root = onNodeWithTag("home_root").getBoundsInRoot()
        val list = onNodeWithTag("home_list").getBoundsInRoot()
        val window = onNodeWithTag("home_root").let { onRootBounds() }
        assertEquals(window.top, root.top)
        assertEquals(window.right, root.right)
        assertEquals(window.bottom, root.bottom)
        assertEquals(root.left + 48.dp, list.left)
        assertEquals(root.right - 48.dp, list.right)
        assertEquals(root.top + 27.dp, list.top)
        listOf(PLAY, DETAILS, "home_hero_title").forEach { tag ->
            val b = onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
            assertTrue(b.left >= root.left + 48.dp && b.top >= root.top + 27.dp, "$tag $b")
        }
    }

    private fun ComposeUiTest.onRootBounds() = onRoot().getBoundsInRoot()

    // AC-20a: entry from the navigation

    /**
     * AC-9 / AC-20a (TV, guest/fallback/personal): Left from Play reaches the side menu; Right enters Home again on
     * Play, or on the remembered card. (The "selected item" part of AC-20a belongs to navigation-restyle, §6.)
     */
    @Test
    fun ac20aEntryFromTheNavigation() {
        val account = Account("0123456789abcdef0123456789abcdef", "Jane Doe", null, emptyList())
        val personal = module {
            single<AuthRepository> { LoadedAuth(account) }
            single<AuthenticatedYouTube> {
                FakeAuthenticatedYouTube().apply {
                    homeFeedResults = mapOf(
                        HomeTopic.ForYou to AppResult.Success(
                            HomeFeed(
                                emptyList(),
                                listOf(FeedSection("Recommended", videoEntries, null)),
                                null,
                            ),
                        ),
                    )
                }
            }
        }
        val fallback = module {
            single<AuthRepository> { LoadedAuth(account) }
            single<AuthenticatedYouTube> {
                FakeAuthenticatedYouTube().apply {
                    homeFeedResults = mapOf(
                        HomeTopic.ForYou to
                            AppResult.Failure(AppError.AuthRequired(AuthRequiredReason.ReauthRequired, "401")),
                    )
                }
            }
        }
        listOf(module { }, fallback, personal).forEach { mode ->
            runComposeUiTest {
                heroApp(DeviceType.Tv, 1920.dp, 1080.dp, mode)
                onNodeWithTag(PLAY).assertIsFocused()
                press(Key.DirectionLeft)
                onNode(inNavigation).assertExists()
                press(Key.DirectionRight)
                onNodeWithTag(PLAY).assertIsFocused()
                // A remembered card is restored instead (Left from card 2 passes card 1, the last one focused).
                press(Key.DirectionDown)
                press(Key.DirectionRight)
                press(Key.DirectionLeft)
                val first = onAllNodes(hasTestTag("home_card_${videos[0].id.value}"))[0]
                first.assertIsFocused()
                press(Key.DirectionLeft)
                onNode(inNavigation).assertExists()
                press(Key.DirectionRight)
                first.assertIsFocused()
            }
            org.koin.core.context.stopKoin()
        }
    }

    private val inNavigation = androidx.compose.ui.test.isFocused() and androidx.compose.ui.test.SemanticsMatcher(
        "is a navigation item",
    ) { node ->
        node.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null }
            ?.startsWith("nav-item-") == true
    }

    private companion object {
        const val PLAY = "home_hero_play"
        const val DETAILS = "home_hero_details"
    }
}
