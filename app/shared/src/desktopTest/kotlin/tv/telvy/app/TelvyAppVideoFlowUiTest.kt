package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import kotlinx.coroutines.asCoroutineDispatcher
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.mp.KoinPlatform
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.Account
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.core.navigation.replacePlayer
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HomeFeed
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.player.PlaybackDefaults
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.feature.player.PlayerViewModel
import tv.telvy.player.api.FrameRateController
import tv.telvy.player.api.NoOpFrameRateController
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.ui.ScaleMode
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import tv.telvy.player.testing.FakePlayerController
import tv.telvy.player.testing.PlayerFixtures
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** features-public AC-51 (per-device video flow) and AC-42 (VideoRoute/PlayerRoute registered) in TelvyApp. */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // one test per device type, plus helpers
class TelvyAppVideoFlowUiTest : TelvyAppUiTest() {
    private val previousLocale = Locale.getDefault()
    private val source = FakeYouTubeSource()
    private val controllers = mutableListOf<FakePlayerController>()
    private val video =
        Fixtures.video.copy(id = PlayerFixtures.videoId, title = "Trending clip", thumbnails = emptyList())
    private val related =
        Fixtures.video.copy(id = VideoId("bbbbbbbbbbb"), title = "Related video", thumbnails = emptyList())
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
    fun setUp() {
        Locale.setDefault(Locale.ENGLISH)
        source.videoDetailsResult = AppResult.Success(
            VideoDetails(
                video = video,
                description = "",
                likeCount = null,
                channel = null,
                tags = emptyList(),
                category = null,
                chapters = emptyList(),
                isUpcoming = false,
            ),
        )
        source.streamsResult = AppResult.Success(PlayerFixtures.streamInfo())
        source.relatedResult = AppResult.Success(listOf(ContentItem.VideoItem(related)))
        source.trendingResult = AppResult.Success(Page(listOf(video), next = null))
    }

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previousLocale)

    private fun ComposeUiTest.videoApp(
        deviceType: DeviceType,
        width: Dp,
        height: Dp,
        extra: Module = module {},
        card: SemanticsMatcher = homeCard,
    ) {
        start(
            module {
                single<YouTubeSource> { source }
                single<PlayerEngine> { engine }
            },
            extra,
        )
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(width, height)) {
                TelvyAppContent(Modifier, deviceType, nav) { appDestinations(nav) }
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodes(card).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
    }

    // tv-home-hero: the hero buttons also name the video; cards are the nodes outside the hero.
    private val homeCard = hasContentDescription("Trending clip", substring = true) and notInHero

    private fun ComposeUiTest.clickHomeCard(card: SemanticsMatcher = homeCard) {
        onAllNodes(card).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    private fun ComposeUiTest.click(tag: String) {
        onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    private fun ComposeUiTest.stack(): List<String> = runOnIdle {
        nav.currentBackStack.value.mapNotNull { entry ->
            val d = entry.destination
            when {
                d.hasRoute<PlayerRoute>() -> "player:" + entry.toRoute<PlayerRoute>().videoId
                d.hasRoute<VideoRoute>() -> "video:" + entry.toRoute<VideoRoute>().videoId
                d.hasRoute<HomeRoute>() -> "home"
                else -> null
            }
        }
    }

    private fun loads(): Int = controllers.sumOf { c -> c.commands.count { it.startsWith("load") } }

    private fun ComposeUiTest.playerViewModel(): PlayerViewModel = runOnIdle {
        val entry = nav.currentBackStack.value.last { it.destination.hasRoute<PlayerRoute>() }
        entry.viewModelStore.keys().map { entry.viewModelStore[it] }.filterIsInstance<PlayerViewModel>().single()
    }

    /** AC-51 (TV): card → player; Details pauses and opens VideoRoute; Back and Play return to the same player. */
    @Test
    fun ac51TvDirectToPlayerWithDetails() = runComposeUiTest {
        videoApp(DeviceType.Tv, 1920.dp, 1080.dp)
        clickHomeCard()
        val id = PlayerFixtures.videoId.value
        assertEquals(listOf("home", "player:$id"), stack())
        val vm = playerViewModel()
        assertEquals(1, loads())
        runOnIdle { controllers.single().becomeReady() }

        click("player_details")
        assertEquals("pause", controllers.single().commands.last())
        assertEquals(listOf("home", "player:$id", "video:$id"), stack())

        press(Key.Back)
        assertEquals(listOf("home", "player:$id"), stack())
        assertSame(vm, playerViewModel())
        assertEquals(1, loads())
        assertEquals(false, controllers.single().state.value.playWhenReady)
        onNodeWithTag("player_overlay").assertExists()

        click("player_details")
        click("video_play")
        assertEquals(listOf("home", "player:$id"), stack())
        assertSame(vm, playerViewModel())
        assertEquals(1, loads())

        click("player_details")
        click("video_related_v_${related.id.value}")
        assertEquals(listOf("home", "player:${related.id.value}"), stack())
    }

    /** AC-51 (Desktop), AC-42: card → VideoRoute → Play → PlayerRoute; Back returns to details; no Details. */
    @Test
    fun ac51DesktopDetailsFirst() = runComposeUiTest {
        videoApp(DeviceType.Desktop, 1280.dp, 800.dp)
        clickHomeCard()
        val id = PlayerFixtures.videoId.value
        assertEquals(listOf("home", "video:$id"), stack())
        onNodeWithTag("video_play").assertIsFocused()
        click("video_play")
        assertEquals(listOf("home", "video:$id", "player:$id"), stack())
        onNodeWithTag("player_controls").assertExists()
        onNodeWithTag("player_details").assertDoesNotExist()
        press(Key.Escape)
        press(Key.Escape)
        assertEquals(listOf("home", "video:$id"), stack())
        assertEquals("release", controllers.single().commands.last())
    }

    /** AC-51 (Phone): card → VideoRoute; a related card opens its details (not the player). */
    @Test
    fun ac51PhoneRelatedOpensDetails() = runComposeUiTest {
        videoApp(DeviceType.Phone, 360.dp, 640.dp)
        clickHomeCard()
        val id = PlayerFixtures.videoId.value
        assertEquals(listOf("home", "video:$id"), stack())
        click("video_play")
        onNodeWithTag("player_details").assertDoesNotExist()
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        onNodeWithTag("video_related_v_${related.id.value}").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals(listOf("home", "video:$id", "video:${related.id.value}"), stack())
    }

    /** A signed-in account whose Home feed has one "Personal clip" card (home-personalized AC-23). */
    private val personalHome = module {
        val account = Account("0123456789abcdef0123456789abcdef", "Jane Doe", null, emptyList())
        val entry = FeedEntry(ContentItem.VideoItem(video.copy(title = "Personal clip")))
        val feed = HomeFeed(emptyList(), listOf(FeedSection("Recommended", listOf(entry), null)), null)
        single<AuthRepository> { LoadedAuth(account) }
        single<AuthenticatedYouTube> {
            FakeAuthenticatedYouTube().apply { homeFeedResults = mapOf(HomeTopic.ForYou to AppResult.Success(feed)) }
        }
    }
    private val personalCard = hasContentDescription("Personal clip", substring = true) and notInHero

    /** home-personalized AC-23 (TV): a personal Home video card opens PlayerRoute directly (AC-51 rule). */
    @Test
    fun homePersonalizedAc23TvPersonalCardOpensThePlayer() = runComposeUiTest {
        videoApp(DeviceType.Tv, 1920.dp, 1080.dp, personalHome, card = personalCard)
        clickHomeCard(personalCard)
        assertEquals(listOf("home", "player:${PlayerFixtures.videoId.value}"), stack())
    }

    /** home-personalized AC-23 (Desktop): a personal Home video card opens VideoRoute. */
    @Test
    fun homePersonalizedAc23DesktopPersonalCardOpensDetails() = runComposeUiTest {
        videoApp(DeviceType.Desktop, 1280.dp, 800.dp, personalHome, card = personalCard)
        clickHomeCard(personalCard)
        assertEquals(listOf("home", "video:${PlayerFixtures.videoId.value}"), stack())
    }

    /** home-personalized AC-23 (Phone): a personal Home video card opens VideoRoute. */
    @Test
    fun homePersonalizedAc23PhonePersonalCardOpensDetails() = runComposeUiTest {
        videoApp(DeviceType.Phone, 360.dp, 640.dp, personalHome, card = personalCard)
        clickHomeCard(personalCard)
        assertEquals(listOf("home", "video:${PlayerFixtures.videoId.value}"), stack())
    }

    /** AC-51 (TV), AC-32: a held remote Back (auto-repeated KeyDowns) pops one screen, on KeyUp. */
    @OptIn(InternalComposeUiApi::class) // raw KeyEvent: the test input API refuses a repeated keyDown
    @Test
    fun ac51TvHeldBackPopsOneScreen() = runComposeUiTest {
        videoApp(DeviceType.Tv, 1920.dp, 1080.dp)
        clickHomeCard()
        val id = PlayerFixtures.videoId.value
        click("player_details")
        assertEquals(listOf("home", "player:$id", "video:$id"), stack())
        repeat(4) { onRoot().performKeyPress(KeyEvent(Key.Back, KeyEventType.KeyDown)) }
        waitForIdle()
        assertEquals(listOf("home", "player:$id", "video:$id"), stack())
        onRoot().performKeyPress(KeyEvent(Key.Back, KeyEventType.KeyUp))
        waitForIdle()
        assertEquals(listOf("home", "player:$id"), stack())
    }

    /** §7 decision 12, AC-41: leaving the player resets Desktop window fullscreen; replacing the player keeps it. */
    @Test
    fun desktopLeavingThePlayerLeavesFullscreen() = runComposeUiTest {
        videoApp(DeviceType.Desktop, 1280.dp, 800.dp)
        clickHomeCard()
        click("video_play")
        val fullscreen = runOnIdle { KoinPlatform.getKoin().get<DesktopFullscreenControl>() }
        runOnIdle { fullscreen.setFullscreen(true) }
        runOnIdle { nav.replacePlayer(PlayerRoute(related.id.value)) }
        waitForIdle()
        assertTrue(fullscreen.isFullscreen.value)
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        assertFalse(fullscreen.isFullscreen.value)
    }

    /** AC-42 (Desktop, §3.10): a background engine loader shows loading without blocking, then the player. */
    @Test
    fun ac42BackgroundEngineLoaderDoesNotBlockComposition() = runComposeUiTest {
        val release = CountDownLatch(1)
        val background = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        videoApp(
            DeviceType.Desktop,
            1280.dp,
            800.dp,
            module {
                single {
                    PlayerEngineLoader(background) {
                        release.await()
                        engine
                    }
                }
            },
        )
        clickHomeCard()
        click("video_play")
        onNodeWithTag(PlayerEngineLoadingTag).assertExists()
        onNodeWithTag("player_controls").assertDoesNotExist()
        assertTrue(controllers.isEmpty())
        release.countDown()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("player_controls").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(PlayerEngineLoadingTag).assertDoesNotExist()
        assertEquals(1, loads())
        background.close()
    }
}
