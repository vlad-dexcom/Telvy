package tv.telvy.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** progressive-seek §3.9: the storyboard model and `frameAt` (AC-17). */
class StoryboardTest {
    private fun sheet(i: Int) = "https://i.ytimg.com/sb/dQw4w9WgXcQ/storyboard3_L2/M$i.jpg?sqp=abc&sigh=rs\$SIG"

    /** 160×90 frames, 5×5 per sheet, 60 frames over 3 sheets, 2 s apart (the shape of YouTube's level 2). */
    private val level = StoryboardLevel(
        urls = List(3) { sheet(it) },
        frameWidth = 160,
        frameHeight = 90,
        columns = 5,
        rows = 5,
        frameCount = 60,
        frameDuration = 2.seconds,
    )

    private fun frame(sheet: Int, column: Int, row: Int) = StoryboardFrame(
        sheet(sheet),
        column * 160,
        row * 90,
        160,
        90
    )

    @Test
    fun progressiveSeekAc17FrameAtMapsPositionsToTheSpriteAndRectangle() {
        assertEquals(frame(0, 0, 0), level.frameAt(Duration.ZERO))
        // Frame 12 (24 s … 25.999 s): mid-sheet, row 2, column 2.
        assertEquals(frame(0, 2, 2), level.frameAt(25_999.milliseconds))
        // Frame 24: the last frame of the first sheet.
        assertEquals(frame(0, 4, 4), level.frameAt(48.seconds))
        // Frame 25: the first frame of the next sheet.
        assertEquals(frame(1, 0, 0), level.frameAt(50.seconds))
        // Past the end: the last frame (59 → sheet 2, frame 9: row 1, column 4).
        assertEquals(frame(2, 4, 1), level.frameAt(10_000.seconds))
        assertEquals(59, level.frameIndexAt(Duration.INFINITE))
        // Negative: the first frame.
        assertEquals(frame(0, 0, 0), level.frameAt((-5).seconds))
    }

    @Test
    fun progressiveSeekAc17LevelsAcceptOnlyAllowedUrlsAndNeverPrintThem() {
        assertFailsWith<IllegalArgumentException> {
            StoryboardLevel(listOf("https://evil.example/sb/M0.jpg"), 160, 90, 5, 5, 25, 2.seconds)
        }
        assertFailsWith<IllegalArgumentException> {
            StoryboardLevel(listOf("http://i.ytimg.com/sb/M0.jpg"), 160, 90, 5, 5, 25, 2.seconds)
        }
        // More frames than the sheets can hold.
        assertFailsWith<IllegalArgumentException> {
            StoryboardLevel(listOf(sheet(0)), 160, 90, 5, 5, 26, 2.seconds)
        }
        assertFailsWith<IllegalArgumentException> { StoryboardLevel(listOf(sheet(0)), 160, 90, 5, 5, 25, 0.seconds) }
        val text = StreamInfo(
            VideoId("dQw4w9WgXcQ"), emptyList(), emptyList(), emptyList(), null, null,
            storyboard = Storyboard(listOf(level))
        ).toString() + level.frameAt(Duration.ZERO)
        assertFalse("ytimg" in text, text)
        assertTrue("frameCount=60" in text, text)
    }
}
