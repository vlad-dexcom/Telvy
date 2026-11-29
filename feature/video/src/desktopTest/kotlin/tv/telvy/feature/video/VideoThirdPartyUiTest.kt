@file:OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)

package tv.telvy.feature.video

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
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
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.Fixtures
import tv.telvy.core.ui.LocalVideoBranding
import tv.telvy.core.ui.VideoBranding
import tv.telvy.core.ui.VideoBrandingProvider
import tv.telvy.data.thirdparty.api.VideoVotes
import tv.telvy.data.thirdparty.testing.FakeDislikeSource
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** third-party AC-26 (dislikes on the details screen) and AC-27 (branded header title). */
class VideoThirdPartyUiTest {
    private val previousLocale = Locale.getDefault()
    private val source = FakeYouTubeSource()
    private val id = Fixtures.video.id
    private val relatedVideo = VideoId("bbbbbbbbbbb")

    @BeforeTest
    fun setUp() {
        Locale.setDefault(Locale.ENGLISH)
        Dispatchers.setMain(UnconfinedTestDispatcher())
        source.videoDetailsResult = AppResult.Success(sampleDetails)
        source.relatedResult = AppResult.Success(
            listOf(ContentItem.VideoItem(Fixtures.video.copy(id = relatedVideo, title = "Related video"))),
        )
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        Locale.setDefault(previousLocale)
    }

    private fun ComposeUiTest.show(
        dislikes: FakeDislikeSource,
        branding: VideoBrandingProvider = VideoBrandingProvider.None,
    ) {
        val viewModel = VideoViewModel(id, source, dislikes)
        setContent {
            Box(Modifier.requiredSize(1280.dp, 800.dp)) {
                CompositionLocalProvider(LocalVideoBranding provides branding) {
                    TelvyRoot(deviceType = DeviceType.Desktop) {
                        VideoScreen(viewModel, { _, _ -> }, {}, {}, {})
                    }
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun ac26DislikesAreShownWithTheEstimateDescription() = runComposeUiTest {
        val dislikes = FakeDislikeSource(mapOf(id to VideoVotes(id, likes = 20, dislikes = 1_234)))
        show(dislikes)
        onNodeWithTag(VideoTags.LIKES).assertTextEquals("10 likes")
        onNodeWithTag(VideoTags.DISLIKES).assertTextEquals("1.2K dislikes")
            .assertContentDescriptionEquals("1.2K dislikes (estimate from Return YouTube Dislike)")
        // Cards (related) never ask for dislikes: only the opened video was looked up.
        onNodeWithTag(VideoTags.related("v_${relatedVideo.value}")).assertExists()
        assertEquals(listOf(id), dislikes.calls)
    }

    @Test
    fun ac26NoVotesMeansNoDislikeItem() = runComposeUiTest {
        show(FakeDislikeSource())
        onNodeWithTag(VideoTags.LIKES).assertExists()
        onNodeWithTag(VideoTags.DISLIKES).assertDoesNotExist()
    }

    @Test
    fun ac27HeaderShowsTheBrandedTitle() = runComposeUiTest {
        show(FakeDislikeSource(), VideoBrandingProvider { VideoBranding("Community title", null) })
        waitUntil { onAllNodes(hasText("Community title")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(VideoTags.TITLE).assertTextEquals("Community title")
    }

    @Test
    fun ac27WithoutBrandingTheHeaderShowsTheYouTubeTitle() = runComposeUiTest {
        show(FakeDislikeSource())
        onNodeWithTag(VideoTags.TITLE).assertTextEquals(Fixtures.video.title)
    }
}
