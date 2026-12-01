package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.test.runTest
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.PoTokenClient
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** `video-python` (rfscVS0vtbw: chapters, tags) and `video-rick` (dQw4w9WgXcQ: AV1/VP9/H.264, subtitles). */
@Suppress("TooManyFunctions")
class VideoFixtureTest : LogCheckingTest() {
    private val python = VideoId("rfscVS0vtbw")
    private val rick = VideoId("dQw4w9WgXcQ")

    private suspend fun pythonVideo() = FixtureSupport.source("video-python").let { fixture ->
        Triple(fixture, fixture.source.videoDetails(python).success(), fixture.source.related(python).success())
    }

    private suspend fun rickStreams(): Pair<FixtureSupport.FixtureSource, StreamInfo> =
        FixtureSupport.source("video-rick").let { it to it.source.streams(rick).success() }

    @Test
    fun ac7VideoDetailsMapMetadata() = runTest {
        val (_, details, _) = pythonVideo()
        val video = details.video
        assertEquals(python, video.id)
        assertTrue(video.title.contains("Python"))
        assertEquals("UC8butISFwT-Wl7EV0hUK0BQ", video.channel.id?.value)
        assertEquals("freeCodeCamp.org", video.channel.name)
        assertEquals(16_012.seconds, video.duration)
        assertTrue(assertNotNull(video.viewCount) > 1_000_000)
        assertTrue(assertNotNull(details.likeCount) > 1_000)
        assertNotNull(video.publishedAt)
        assertFalse(video.isLive)
        assertTrue(video.thumbnails.isNotEmpty() && video.thumbnails.all { it.url.startsWith("https://") })
        val channel = assertNotNull(details.channel)
        assertTrue(channel.avatar.isNotEmpty() && assertNotNull(channel.subscriberCount) > 1_000_000)
        assertTrue(details.description.isNotBlank())
        assertFalse(Regex("<[a-zA-Z/][^>]*>").containsMatchIn(details.description), "HTML in description")
        assertTrue(details.tags.isNotEmpty())
        assertEquals("Education", details.category)
        assertTrue(details.chapters.size >= 10)
        assertEquals(0.seconds, details.chapters.first().start)
        assertTrue(details.chapters.zipWithNext().all { (a, b) -> a.start < b.start })
        assertFalse(details.isUpcoming)
    }

    @Test
    fun ac14RelatedComesFromTheSameExtraction() = runTest {
        val fixture = FixtureSupport.source("video-python")
        fixture.source.videoDetails(python).success()
        val requests = fixture.requests.all.size
        val related = fixture.source.related(python).success()
        assertTrue(related.isNotEmpty())
        related.filterIsInstance<ContentItem.VideoItem>().forEach { assertTrue(it.video.title.isNotBlank()) }
        assertEquals(requests, fixture.requests.all.size, "related made requests of its own")
    }

    @Test
    fun ac23DetailsStreamsAndRelatedShareOneExtraction() = runTest {
        val (fixture, _, _) = pythonVideo()
        val requests = fixture.requests.all.size
        fixture.source.streams(python).success()
        assertEquals(requests, fixture.requests.all.size)
        assertEquals(1, fixture.source.cachedExtractions)
    }

    @Test
    fun ac8StreamsAreProgressiveVideoOnlyWithMappedCodecsAndDashFields() = runTest {
        val (_, streams) = rickStreams()
        val codecs = streams.video.map { it.codec }.toSet()
        assertEquals(setOf(VideoCodec.AV1, VideoCodec.VP9, VideoCodec.H264), codecs)
        streams.video.forEach { stream ->
            assertTrue(stream.width > 0 && stream.height > 0 && stream.fps > 0 && stream.bitrate > 0, "$stream")
            assertTrue(stream.mimeType.startsWith("video/"), stream.mimeType)
            assertNotNull(stream.itag)
            assertTrue(assertNotNull(stream.contentLength) > 0)
            val init = assertNotNull(stream.initRange)
            val index = assertNotNull(stream.indexRange)
            assertTrue(init.first == 0L && index.first > init.last, "$init $index")
            assertFalse(stream.isHdr, "no HDR itags in this fixture")
            assertTrue(stream.url.startsWith("https://") && "googlevideo.com/videoplayback" in stream.url)
        }
        assertTrue(streams.audio.isNotEmpty())
        assertTrue(streams.audio.all { it.mimeType.startsWith("audio/") && it.isDefault })
        assertEquals(setOf("opus", "mp4a.40.2", "mp4a.40.5"), streams.audio.map { it.codecName }.toSet())
    }

    @Test
    fun ac10SubtitlesPointToWebVtt() = runTest {
        // Own scenario: the subtitle URL must come from a live (unscrubbed) player response when recording.
        val fixture = FixtureSupport.source("video-subtitles")
        val streams = fixture.source.streams(rick).success()
        assertTrue(streams.subtitles.isNotEmpty())
        assertTrue(streams.subtitles.any { it.isAutoGenerated } && streams.subtitles.any { !it.isAutoGenerated })
        assertTrue(streams.subtitles.any { it.language == "en" })
        streams.subtitles.forEach { track ->
            assertTrue(track.url.startsWith("https://www.youtube.com/api/timedtext?"), "not a timed-text URL")
            assertTrue("&fmt=vtt" in track.url || "?fmt=vtt" in track.url)
            assertEquals(1, Regex("[?&]fmt=").findAll(track.url).count())
        }
        val english = streams.subtitles.first { it.language == "en" && !it.isAutoGenerated }
        val vtt = fixture.downloader.get(english.url).responseBody()
        assertTrue(vtt.startsWith("WEBVTT"), "subtitle response is not WebVTT")
    }

    @Test
    fun ac11VisionOsStreamsCarryTheVisionOsUserAgentOnly() = runTest {
        val (_, streams) = rickStreams()
        assertTrue(streams.video.all { YoutubeParsingHelper.isVisionOsStreamingUrl(it.url) })
        val expected = YoutubeParsingHelper.getVisionOsUserAgent(NewPipe.getPreferredLocalization())
        assertEquals(mapOf("User-Agent" to expected), streams.requestHeaders)
    }

    @Test
    fun ac13ExpiresAtIsTheSmallestExpireParameterAndDurationIsSet() = runTest {
        val (_, streams) = rickStreams()
        val urls = streams.video.map { it.url } + streams.audio.map { it.url }
        val expected = urls.map { Regex("[?&]expire=(\\d+)").find(it)!!.groupValues[1].toLong() }.min()
        assertEquals(Instant.fromEpochSeconds(expected), streams.expiresAt)
        assertEquals(213.seconds, streams.duration)
        assertFalse(streams.isLive)
    }

    /** progressive-seek AC-16: the recorded player response's storyboard spec maps to checked levels. */
    @Test
    fun progressiveSeekAc16StoryboardFromTheRecordedPlayerResponse() = runTest {
        val (_, streams) = rickStreams()
        val levels = streams.storyboard!!.levels
        assertEquals(listOf(80 to 45, 160 to 90), levels.map { it.frameWidth to it.frameHeight })
        assertEquals(listOf(10 to 10, 5 to 5), levels.map { it.columns to it.rows })
        assertEquals(listOf(108, 108), levels.map { it.frameCount })
        assertEquals(listOf(2.seconds, 2.seconds), levels.map { it.frameDuration })
        assertEquals(listOf(2, 5), levels.map { it.urls.size })
        val sheets = levels[1].urls
        assertTrue(
            sheets.all { it.startsWith("https://i.ytimg.com/sb/dQw4w9WgXcQ/storyboard3_L2/M") },
            "${sheets.size}"
        )
        assertTrue(sheets.none { '$' in it.substringBefore("sigh=") })
    }

    @Test
    fun ac4StreamInfoToStringContainsNoUrl() = runTest {
        val (_, streams) = rickStreams()
        val text = streams.toString()
        assertFalse("://" in text || "googlevideo" in text || "expire=" in text, text.take(300))
        assertNull(streams.dashUrl?.takeIf { it in text })
    }

    @Test
    fun ac31CanaryNewPipeDoesNotUseThePoTokenProvider() = runTest {
        val provider = FakePoTokenProvider()
        val fixture = FixtureSupport.source("video-canary", poTokenProvider = provider)
        val streams = fixture.source.streams(rick).success()
        assertTrue(streams.video.isNotEmpty())
        // If this fails, NewPipe calls the provider again: re-enable the full AC-31 (spec §7 decision 11).
        assertEquals(0, provider.calls.get(), "NewPipe started calling the PoTokenProvider")
        fixture.requests.all.forEach { request ->
            val text = request.url + request.body.orEmpty() + request.headers
            TestTokens.all.forEach { assertFalse(it in text, "request contains a provider token") }
        }
        assertTrue(provider.clients.all { it == PoTokenClient.Web })
    }
}
