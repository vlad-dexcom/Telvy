package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.CoroutineScope
import org.koin.dsl.module
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.navigation.LibraryRoute
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PlaybackHistory
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.library.DefaultPlaybackHistory
import tv.telvy.feature.player.PlaybackDefaults
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.player.api.FrameRateController
import tv.telvy.player.api.NoOpFrameRateController
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.ui.ScaleMode
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import tv.telvy.player.testing.FakePlayerController
import tv.telvy.player.testing.PlayerFixtures
import java.util.Collections
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** library AC-32: resume end to end in TelvyApp with fakes and the real DefaultPlaybackHistory on a real database. */
@OptIn(ExperimentalTestApi::class)
class TelvyAppResumeUiTest : TelvyAppUiTest() {
    private val previousLocale = Locale.getDefault()
    private val controllers = Collections.synchronizedList(mutableListOf<FakePlayerController>())
    private val video =
        Fixtures.video.copy(id = PlayerFixtures.videoId, title = "Trending clip", thumbnails = emptyList())
    private val source = FakeYouTubeSource().apply {
        videoDetailsResult = AppResult.Success(
            VideoDetails(video, "", null, null, emptyList(), null, emptyList(), isUpcoming = false),
        )
        streamsResult = AppResult.Success(PlayerFixtures.streamInfo())
        relatedResult = AppResult.Success(emptyList<ContentItem>())
        trendingResult = AppResult.Success(Page(listOf(video), next = null))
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

    /** Waits in real time: history I/O runs on the app scope and dispatchers.io, not on the test clock. */
    private fun ComposeUiTest.awaitReal(message: String, condition: () -> Boolean) {
        repeat(REAL_WAIT_STEPS) {
            waitForIdle()
            if (condition()) return
            Thread.sleep(REAL_WAIT_STEP_MS)
        }
        waitForIdle()
        assertTrue(condition(), message)
    }

    private fun ComposeUiTest.click(tag: String) {
        onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    private fun ComposeUiTest.openPlayerFromDetails(expectedControllers: Int) {
        awaitReal("details shown") { onAllNodes(hasTestTag("video_play")).fetchSemanticsNodes().isNotEmpty() }
        click("video_play")
        awaitReal("player loaded") {
            controllers.size == expectedControllers &&
                controllers.last().commands.any { it.startsWith("load(") }
        }
    }

    /**
     * library AC-32 (Desktop, guest): play to 2:05 and go back; the Library History card lists the video first with
     * its progress, and opening it again loads at 125 s.
     */
    @Test
    fun libraryAc32ResumeFromLibraryHistory() = runComposeUiTest {
        start(
            module {
                single<YouTubeSource> { source }
                single<PlayerEngine> { engine }
                single<AuthenticatedYouTube> { FakeAuthenticatedYouTube() }
                single<PlaybackHistory> {
                    DefaultPlaybackHistory(get(), get(), get(), get(), get(), get<CoroutineScope>(AppScope))
                }
                single { PlaybackHistoryLoader(get<DispatcherProvider>().io) { getKoin().get<PlaybackHistory>() } }
            },
        )
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(1280.dp, 800.dp)) {
                TelvyAppContent(Modifier, DeviceType.Desktop, nav) { appDestinations(nav) }
            }
        }
        val homeCard = hasContentDescription("Trending clip", substring = true) and notInContinueWatching
        awaitReal("home card") { onAllNodes(homeCard).fetchSemanticsNodes().isNotEmpty() }
        onAllNodes(homeCard).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        openPlayerFromDetails(expectedControllers = 1)
        val first = controllers.single()
        runOnIdle {
            first.becomeReady()
            first.advanceTo(125.seconds)
        }
        waitForIdle()
        runOnIdle { nav.popBackStack() }
        waitForIdle()

        runOnIdle { nav.navigate(LibraryRoute) }
        val historyCard = hasContentDescription("Trending clip", substring = true)
        awaitReal("history card with progress") {
            onAllNodes(historyCard).fetchSemanticsNodes().firstOrNull()?.let { node ->
                node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
                    .any { it.contains("Watched") }
            } == true
        }
        onAllNodes(historyCard).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        openPlayerFromDetails(expectedControllers = 2)
        assertEquals(125.seconds, controllers.last().progress.value.position)
    }

    private companion object {
        const val REAL_WAIT_STEPS = 100
        const val REAL_WAIT_STEP_MS = 50L
    }
}
