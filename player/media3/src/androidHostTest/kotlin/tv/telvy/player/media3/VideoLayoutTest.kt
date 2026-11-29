package tv.telvy.player.media3

import androidx.compose.ui.unit.IntSize
import org.junit.Test
import tv.telvy.player.api.ui.ScaleMode
import kotlin.test.assertEquals

/** AC-27: pure layout of the video surface. */
class VideoLayoutTest {
    private val video = IntSize(1920, 1080)
    private val container = IntSize(1200, 900)

    @Test
    fun ac27FitLetterboxesToFullWidth() {
        assertEquals(IntSize(1200, 675), videoLayoutSize(video, container, ScaleMode.Fit))
    }

    @Test
    fun ac27FillStretchesToTheContainer() {
        assertEquals(container, videoLayoutSize(video, container, ScaleMode.Fill))
    }

    @Test
    fun ac27ZoomCoversWithFullHeightAndCroppedWidth() {
        assertEquals(IntSize(1600, 900), videoLayoutSize(video, container, ScaleMode.Zoom))
    }

    @Test
    fun ac27UnknownVideoSizeFillsTheContainer() {
        ScaleMode.entries.forEach { assertEquals(container, videoLayoutSize(IntSize.Zero, container, it)) }
    }
}
