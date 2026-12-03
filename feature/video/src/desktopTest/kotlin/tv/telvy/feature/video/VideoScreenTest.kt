@file:OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)

package tv.telvy.feature.video

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.youtube.api.Chapter
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Suppress("TooManyFunctions")
class VideoScreenTest {
    private val previousLocale = Locale.getDefault()
    private val source = FakeYouTubeSource()
    private val events = mutableListOf<String>()
    private val related = listOf(
        ContentItem.VideoItem(Fixtures.video.copy(id = VideoId("bbbbbbbbbbb"), title = "Related video")),
        ContentItem.ChannelItem(Fixtures.channel, "desc", 3),
        ContentItem.PlaylistItem(Fixtures.playlist),
    )
    private val uriOpened = mutableListOf<String>()

    @BeforeTest
    fun setUp() {
        Locale.setDefault(Locale.ENGLISH)
        Dispatchers.setMain(UnconfinedTestDispatcher())
        source.relatedResult = AppResult.Success(related)
        source.videoDetailsResult = AppResult.Success(
            sampleDetails.copy(chapters = listOf(Chapter(Duration.ZERO, "Intro"), Chapter(90.seconds, "Main part"))),
        )
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        Locale.setDefault(previousLocale)
    }

    private fun ComposeUiTest.show(
        deviceType: DeviceType,
        width: Int,
        height: Int,
        onPlayOnTv: ((VideoId) -> Unit)? = null,
    ) {
        val viewModel = VideoViewModel(Fixtures.video.id, source)
        setContent {
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                CompositionLocalProvider(
                    LocalUriHandler provides object : UriHandler {
                        override fun openUri(uri: String) {
                            uriOpened += uri
                        }
                    },
                ) {
                    TelvyRoot(deviceType = deviceType) {
                        VideoScreen(
                            viewModel = viewModel,
                            onPlay = { id: VideoId, start: Duration -> events += "play(${id.value},$start)" },
                            onOpenVideo = { id: VideoId -> events += "video(${id.value})" },
                            onOpenChannel = { id: ChannelId -> events += "channel(${id.value})" },
                            onOpenPlaylist = { id: PlaylistId -> events += "playlist(${id.value})" },
                            onPlayOnTv = onPlayOnTv,
                        )
                    }
                }
            }
        }
        waitForIdle()
    }

    /** User decision 2026-12-02: cards show only the date; the video screen shows the views (with the date). */
    @Test
    fun videoScreenShowsTheViews() = runComposeUiTest {
        show(DeviceType.Desktop, 1280, 800)
        onNode(hasText("1.5B views", substring = true)).assertExists()
    }

    /** AC-25: Play has initial focus on TV and Desktop and calls onPlay(id, 0); chapters, channel and related work. */
    @Test
    fun ac25PlayChaptersChannelAndRelated() = runComposeUiTest {
        show(DeviceType.Tv, 1920, 1080)
        onNodeWithTag(VideoTags.PLAY).assertIsFocused()
        onNodeWithTag(VideoTags.PLAY).performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithTag(VideoTags.chapter(90.seconds)).performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithTag(VideoTags.CHANNEL).performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithTag(VideoTags.related("v_bbbbbbbbbbb")).performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithTag(
            VideoTags.related("c_${Fixtures.channel.id.value}")
        ).performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithTag(
            VideoTags.related("p_${Fixtures.playlist.id.value}")
        ).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals(
            listOf(
                "play(dQw4w9WgXcQ,0s)",
                "play(dQw4w9WgXcQ,1m 30s)",
                "channel(${Fixtures.channel.id.value})",
                "video(bbbbbbbbbbb)",
                "channel(${Fixtures.channel.id.value})",
                "playlist(${Fixtures.playlist.id.value})",
            ),
            events,
        )
    }

    /** remote-sender AC-S38: "Play on TV" next to Play on Phone only; it hands over the video's ID. */
    @Test
    fun senderAcS38PlayOnTvOnPhoneOnly() {
        runComposeUiTest {
            show(DeviceType.Phone, 400, 800, onPlayOnTv = { events += "tv(${it.value})" })
            onNodeWithTag(VideoTags.PLAY_ON_TV).performSemanticsAction(SemanticsActions.OnClick)
            waitForIdle()
            assertEquals(listOf("tv(dQw4w9WgXcQ)"), events)
        }
        listOf(DeviceType.Tv to (1920 to 1080), DeviceType.Desktop to (1280 to 800)).forEach { (device, size) ->
            runComposeUiTest {
                show(device, size.first, size.second, onPlayOnTv = { events += "tv" })
                onNodeWithTag(VideoTags.PLAY).assertExists()
                onNodeWithTag(VideoTags.PLAY_ON_TV).assertDoesNotExist()
            }
        }
    }

    /** AC-25: Desktop also focuses Play first. */
    @Test
    fun ac25DesktopPlayHasInitialFocus() = runComposeUiTest {
        show(DeviceType.Desktop, 1280, 800)
        onNodeWithTag(VideoTags.PLAY).assertIsFocused()
    }

    /** AC-25: an upcoming video shows "Premieres soon" and no Play. */
    @Test
    fun ac25UpcomingShowsPremieresSoon() = runComposeUiTest {
        source.videoDetailsResult = AppResult.Success(sampleDetails.copy(isUpcoming = true))
        show(DeviceType.Desktop, 1280, 800)
        onNodeWithText("Premieres soon").assertExists()
        onNodeWithTag(VideoTags.PLAY).assertDoesNotExist()
    }

    /** AC-25: description URLs have no link semantics, and clicking does not reach the UriHandler. */
    @Test
    fun ac25DescriptionHasNoLinks() = runComposeUiTest {
        show(DeviceType.Desktop, 1280, 800)
        val node = onNodeWithTag(VideoTags.DESCRIPTION)
        val config = node.fetchSemanticsNode().config
        assertTrue(SemanticsActions.OnClick !in config)
        assertTrue(SemanticsProperties.LinkTestMarker !in config)
        assertTrue(config.none { it.key.name.contains("Link", ignoreCase = true) })
        assertTrue(uriOpened.isEmpty())
        onNodeWithTag(VideoTags.TOGGLE_DESCRIPTION).performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithText("Show less").assertExists()
    }

    /** AC-49: two columns on TV and Desktop, one column on a compact phone. */
    @Test
    fun ac49AdaptiveColumns() = runComposeUiTest {
        show(DeviceType.Phone, 360, 640)
        onNodeWithTag(VideoTags.SINGLE_COLUMN).assertExists()
        onNodeWithTag(VideoTags.TWO_COLUMNS).assertDoesNotExist()
        onNodeWithTag(VideoTags.SINGLE_COLUMN).performScrollToNode(hasTestTag(VideoTags.related("v_bbbbbbbbbbb")))
    }

    /** AC-49: TV uses two columns. */
    @Test
    fun ac49TvTwoColumns() = runComposeUiTest {
        show(DeviceType.Tv, 1920, 1080)
        onNodeWithTag(VideoTags.TWO_COLUMNS).assertExists()
        onNodeWithTag(VideoTags.RELATED).assertExists()
    }
}
