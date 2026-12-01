@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.youtube.api.Chapter
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** player-overlay-restyle AC-10 (seek-bar geometry) and AC-11 (chapters). */
class PlayerOverlayGeometryTest {
    private val previousSink = Log.sink

    @BeforeTest
    fun setUp() {
        Log.sink = RecordingLogSink()
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        Log.sink = previousSink
    }

    @Suppress("LongParameterList") // mirrors timelineGeometry with defaults
    private fun geometry(
        position: Duration = 0.seconds,
        buffered: Duration = 0.seconds,
        duration: Duration? = 100.seconds,
        segments: List<Segment> = emptyList(),
        chapters: List<Chapter> = emptyList(),
        isLive: Boolean = false,
    ) = timelineGeometry(1000f, position, buffered, duration, segments, chapters, isLive)

    private fun chapter(seconds: Int, title: String = "c$seconds") = Chapter(seconds.seconds, title)

    /** AC-10: played/buffered fractions; a position beyond the duration is clamped to 1. */
    @Test
    fun restyleAc10FractionsAreClamped() {
        val g = geometry(position = 25.seconds, buffered = 50.seconds)
        assertEquals(0.25f, g.played)
        assertEquals(0.5f, g.buffered)
        assertTrue(g.showThumb)
        assertEquals(1f, geometry(position = 150.seconds, buffered = 200.seconds).played)
    }

    /** AC-10: a segment crossing the end is clamped; one outside the item is dropped. */
    @Test
    fun restyleAc10SegmentsAreClamped() {
        val g = geometry(
            segments = listOf(
                Segment(10.seconds, 20.seconds, SegmentCategory.Sponsor),
                Segment(90.seconds, 130.seconds, SegmentCategory.Outro),
                Segment(120.seconds, 130.seconds, SegmentCategory.Filler),
            ),
        )
        assertEquals(listOf(0.1f..0.2f, 0.9f..1f), g.segments)
    }

    /** AC-10: chapter at 0 → no marker; unsorted and duplicate chapters → sorted, one marker per x. */
    @Test
    fun restyleAc10ChapterMarkers() {
        val sorted = geometry(chapters = listOf(chapter(0), chapter(60), chapter(25)))
        assertEquals(listOf(250f, 600f), sorted.chapterMarkers)
        assertEquals(
            listOf(250f, 600f),
            geometry(chapters = listOf(chapter(60), chapter(25), chapter(60, "dup"), chapter(100), chapter(-5)))
                .chapterMarkers,
        )
    }

    /** AC-10: a live item and a zero duration draw no thumb, no markers and no ranges. */
    @Test
    fun restyleAc10LiveAndZeroDuration() {
        val segments = listOf(Segment(10.seconds, 20.seconds, SegmentCategory.Sponsor))
        val chapters = listOf(chapter(0), chapter(30))
        listOf(
            geometry(position = 30.seconds, segments = segments, chapters = chapters, isLive = true),
            geometry(position = 30.seconds, duration = Duration.ZERO, segments = segments, chapters = chapters),
            geometry(position = 30.seconds, duration = null, segments = segments, chapters = chapters),
        ).forEach { g ->
            assertFalse(g.showThumb)
            assertTrue(g.chapterMarkers.isEmpty())
            assertTrue(g.segments.isEmpty())
            assertEquals(0f, g.played)
        }
    }

    /** AC-11: sanitizeChapters drops out-of-range starts, sorts, deduplicates and caps at 100. */
    @Test
    fun restyleAc11SanitizeChapters() {
        val result = sanitizeChapters(
            listOf(chapter(60, "b"), chapter(-1), chapter(0, "a"), chapter(60, "dup"), chapter(100), chapter(150)),
            100.seconds,
            isLive = false,
        )
        assertEquals(listOf(chapter(0, "a"), chapter(60, "b")), result)
        val many = (0 until 150).map { chapter(it) }
        assertEquals(MaxChapters, sanitizeChapters(many, 1000.seconds, isLive = false).size)
    }

    /** AC-11: a single chapter, a live item or a null/zero duration → empty. */
    @Test
    fun restyleAc11SanitizeChaptersEmptyCases() {
        val two = listOf(chapter(0), chapter(30))
        assertTrue(sanitizeChapters(listOf(chapter(0), chapter(200)), 100.seconds, isLive = false).isEmpty())
        assertTrue(sanitizeChapters(two, 100.seconds, isLive = true).isEmpty())
        assertTrue(sanitizeChapters(two, null, isLive = false).isEmpty())
        assertTrue(sanitizeChapters(two, Duration.ZERO, isLive = false).isEmpty())
    }

    /** AC-11: the current chapter is the last one that started; none before the first start. */
    @Test
    fun restyleAc11CurrentChapter() {
        val chapters = listOf(chapter(10), chapter(60), chapter(120))
        assertNull(currentChapter(chapters, 5.seconds))
        assertEquals(chapter(60), currentChapter(chapters, 75.seconds))
        assertEquals(chapter(120), currentChapter(chapters, 120.seconds))
        assertNull(currentChapter(emptyList(), 75.seconds))
    }

    /** AC-11: the VM fills `chapters` from the resolve's VideoDetails, without an extra videoDetails call. */
    @Test
    fun restyleAc11ViewModelSetsChaptersFromTheResolve() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val chapters = listOf(chapter(0, "Intro"), chapter(60, "Middle"), chapter(120, "End"))
        val source = PlayerTestData.source().apply {
            videoDetailsResult = AppResult.Success(PlayerTestData.details.copy(chapters = chapters))
        }
        val h = PlayerHarness(source = source)
        assertEquals(chapters, h.viewModel.state.value.chapters)
        assertEquals(1, source.count("videoDetails"))
        h.clear()
    }
}
