package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.navigation.ChannelRoute
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.PlaylistRoute
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.youtube.api.ChannelDetails
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PlaylistPage
import tv.telvy.data.youtube.api.SearchResult
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.api.YouTubeSource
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

/**
 * features-public AC-48 (ChannelRoute/PlaylistRoute registered with the real screens, and channel/playlist callbacks
 * of search, video and player navigate there) and the PR-D part of AC-51 (channel/playlist cards follow the
 * per-device video flow).
 */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus navigation helpers.
class TelvyAppChannelPlaylistUiTest : TelvyAppUiTest() {
    private val previousLocale = Locale.getDefault()
    private val video =
        Fixtures.video.copy(id = PlayerFixtures.videoId, title = "Channel video", thumbnails = emptyList())
    private val playlist = Fixtures.playlist.copy(id = PlaylistId("PLsample"), title = "Sample list")
    private val source = FakeYouTubeSource().apply {
        channelResult = AppResult.Success(
            ChannelDetails(Fixtures.channel, "@sample", "", emptyList(), false, listOf(ChannelTab.Videos)),
        )
        channelTabResult = AppResult.Success(
            Page(listOf(ContentItem.VideoItem(video), ContentItem.PlaylistItem(playlist)), next = null),
        )
        playlistResult = AppResult.Success(PlaylistPage(playlist, null, Page(listOf(video), next = null)))
        playlistItemsResult = AppResult.Success(Page(emptyList(), next = null))
        videoDetailsResult = AppResult.Success(
            VideoDetails(video, "", null, Fixtures.channel, emptyList(), null, emptyList(), isUpcoming = false),
        )
        streamsResult = AppResult.Success(PlayerFixtures.streamInfo())
        relatedResult = AppResult.Success(listOf(ContentItem.PlaylistItem(playlist)))
        trendingResult = AppResult.Success(Page(emptyList(), next = null))
        searchSuggestionsResult = AppResult.Success(emptyList())
        searchResult = AppResult.Success(
            SearchResult(
                listOf(ContentItem.ChannelItem(Fixtures.channel, null, null), ContentItem.PlaylistItem(playlist)),
                next = null,
                suggestion = null,
                isCorrected = false,
            ),
        )
    }
    private val engine = object : PlayerEngine {
        override fun createController(): PlayerController = FakePlayerController()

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

    private fun test(deviceType: DeviceType, block: ComposeUiTest.() -> Unit) {
        val (width, height) = when (deviceType) {
            DeviceType.Tv -> 1920 to 1080
            DeviceType.Phone -> 360 to 640
            DeviceType.Desktop -> 1280 to 800
        }
        runDesktopComposeUiTest(width, height) {
            start(
                module {
                    single<YouTubeSource> { source }
                    single<PlayerEngine> { engine }
                },
            )
            setContent {
                nav = rememberNavController()
                TelvyAppContent(Modifier, deviceType, nav) { appDestinations(nav) }
            }
            waitForIdle()
            block()
        }
    }

    private fun ComposeUiTest.go(block: NavHostController.() -> Unit) {
        runOnIdle { nav.block() }
        waitForIdle()
    }

    private fun ComposeUiTest.click(matcher: SemanticsMatcher) {
        waitUntil(timeoutMillis = 5_000) { onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        onAllNodes(matcher).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    private fun ComposeUiTest.routes(): List<String> = runOnIdle {
        nav.currentBackStack.value.mapNotNull { entry ->
            val destination = entry.destination
            when {
                destination.hasRoute<ChannelRoute>() -> "channel"
                destination.hasRoute<PlaylistRoute>() -> "playlist"
                destination.hasRoute<VideoRoute>() -> "video"
                destination.hasRoute<PlayerRoute>() -> entry.toRoute<PlayerRoute>().let { "player:${it.playlistId}" }
                destination.hasRoute<SearchRoute>() -> "search"
                else -> null
            }
        }
    }

    /** AC-48, AC-51 (TV): a channel video card opens the player directly; a playlist card opens the playlist. */
    @Test
    fun ac48Ac51TvChannelCardsOpenPlayerAndPlaylist() = test(DeviceType.Tv) {
        go { navigate(ChannelRoute(Fixtures.channel.id.value)) }
        click(hasText("Channel video"))
        assertEquals(listOf("channel", "player:null"), routes())
        go { popBackStack() }
        click(hasText("Sample list"))
        assertEquals(listOf("channel", "playlist"), routes())
    }

    /** AC-48, AC-51 (Phone, Desktop): a channel video card opens the video details first. */
    @Test
    fun ac48Ac51PhoneAndDesktopChannelCardOpensDetails() {
        listOf(DeviceType.Phone, DeviceType.Desktop).forEach { deviceType ->
            test(deviceType) {
                go { navigate(ChannelRoute(Fixtures.channel.id.value)) }
                click(hasText("Channel video"))
                assertEquals(listOf("channel", "video"), routes(), deviceType.name)
            }
            stopKoin()
        }
    }

    /** AC-48: Play all and an item open the player in playlist context; the owner row opens the channel. */
    @Test
    fun ac48PlaylistPlaysInContextAndOpensOwner() = test(DeviceType.Desktop) {
        go { navigate(PlaylistRoute("PLsample")) }
        click(hasText("Play all"))
        assertEquals(listOf("playlist", "player:PLsample"), routes())
        go { popBackStack() }
        click(hasText("Channel video"))
        assertEquals(listOf("playlist", "player:PLsample"), routes())
        go { popBackStack() }
        click(hasTestTag("playlist:owner"))
        assertEquals(listOf("playlist", "channel"), routes())
    }

    /** AC-48: search channel and playlist results open ChannelRoute and PlaylistRoute. */
    @Test
    fun ac48SearchResultsOpenChannelAndPlaylist() = test(DeviceType.Desktop) {
        go { navigate(SearchRoute) }
        onNode(hasContentDescription("Search query")).performTextInput("sample")
        press(Key.Enter)
        click(hasContentDescription("Channel Sample Channel", substring = true))
        assertEquals(listOf("search", "channel"), routes())
        go { popBackStack() }
        click(hasContentDescription("Playlist Sample list", substring = true))
        assertEquals(listOf("search", "playlist"), routes())
    }

    /** AC-48: the video screen's channel row and related playlist card open ChannelRoute and PlaylistRoute. */
    @Test
    fun ac48VideoOpensChannelAndPlaylist() = test(DeviceType.Desktop) {
        go { navigate(VideoRoute(video.id.value)) }
        click(hasTestTag("video_channel"))
        assertEquals(listOf("video", "channel"), routes())
        go { popBackStack() }
        click(hasContentDescription("Playlist Sample list", substring = true))
        assertEquals(listOf("video", "playlist"), routes())
    }

    /** AC-48: the player overlay's channel button opens ChannelRoute. */
    @Test
    fun ac48PlayerOpensChannel() = test(DeviceType.Desktop) {
        go { navigate(PlayerRoute(video.id.value)) }
        click(hasTestTag("player_channel"))
        assertEquals(listOf("player:null", "channel"), routes())
    }

    /** AC-6 with the real screens: invalid IDs show "not found" and make no YouTubeSource call. */
    @Test
    fun ac6InvalidChannelAndPlaylistIdsMakeNoRequest() = test(DeviceType.Desktop) {
        val before = source.calls.size
        listOf(ChannelRoute("abc"), PlaylistRoute("")).forEach { route ->
            go { navigate(route) }
            onNode(hasText("This content was not found.")).assertExists()
        }
        assertTrue(source.calls.drop(before).none { it.startsWith("channel") || it.startsWith("playlist") })
    }
}
