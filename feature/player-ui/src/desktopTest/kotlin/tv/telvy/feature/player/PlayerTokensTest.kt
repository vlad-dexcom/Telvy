package tv.telvy.feature.player

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.player.api.PlaybackProgress
import tv.telvy.player.api.PlayerState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
class PlayerTokensTest {
    private val colors = darkTelvyColors()

    /** designsystem-v2 AC-14: the LIVE label is drawn on `colors.live` with `colors.onLive` text. */
    @Test
    fun ac14LiveLabelUsesLiveTokens() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(3f)) {
                TelvyTheme { LiveLabel() }
            }
        }
        val pixels = onNodeWithTag(PlayerTags.LIVE).captureToImage().toPixelMap()
        val counts = (0 until pixels.height).flatMap { y -> (0 until pixels.width).map { x -> pixels[x, y] } }
            .groupingBy { it }.eachCount()
        assertEquals(colors.live, counts.maxBy { it.value }.key, "dominant fill")
        assertTrue((counts[colors.onLive] ?: 0) > 0, "onLive text pixels")
    }

    /** designsystem-v2 AC-14: SponsorBlock segments use `colors.segmentMarker`, which differs from `primary`. */
    @Test
    fun ac14SegmentsUseSegmentMarker() = runComposeUiTest {
        assertNotEquals(colors.primary, colors.segmentMarker)
        val state = uiState(
            progress = PlaybackProgress(
                position = 20.seconds,
                bufferedPosition = Duration.ZERO,
                duration = 100.seconds,
            ),
            segments = listOf(Segment(50.seconds, 60.seconds, SegmentCategory.Sponsor)),
        )
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                TelvyTheme {
                    TimelineBar(state, Modifier.size(300.dp, 24.dp).testTag("bar"), onSeek = null)
                }
            }
        }
        val pixels = onNodeWithTag("bar").captureToImage().toPixelMap()
        assertEquals(colors.segmentMarker, pixels[165, 12], "segment")
        assertEquals(colors.primary, pixels[30, 12], "played range")
    }

    private fun uiState(progress: PlaybackProgress, segments: List<Segment>) = PlayerUiState(
        videoId = PlayerTestData.videoId,
        title = null,
        channel = null,
        player = PlayerState.Initial,
        progress = progress,
        cues = emptyList(),
        overlayVisible = true,
        menu = null,
        segments = segments,
        segmentPrompt = null,
        upNext = null,
        error = null,
        isResolving = false,
    )
}
