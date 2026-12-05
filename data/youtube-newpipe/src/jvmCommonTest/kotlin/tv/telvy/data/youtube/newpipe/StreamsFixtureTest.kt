package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.AudioTrackType
import tv.telvy.core.model.VideoId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class StreamsFixtureTest : LogCheckingTest() {
    @Test
    fun ac9MultiAudioTracksAreMapped() = runTest {
        val fixture = FixtureSupport.source("video-multi-audio")
        val audio = fixture.source.streams(VideoId("6C-xmYnZ_Rc")).success().audio
        val tracks = audio.groupBy { it.trackId }
        assertTrue(tracks.size >= 10, "only ${tracks.size} tracks")
        assertTrue(tracks.keys.all { it != null })
        tracks.values.forEach { streams ->
            assertEquals(1, streams.map { Triple(it.displayName, it.language, it.trackType) }.toSet().size)
            assertTrue(streams.all { it.isDefault } || streams.none { it.isDefault }, "flag differs inside a track")
        }
        val original = audio.filter { it.trackType == AudioTrackType.Original }
        assertTrue(original.isNotEmpty() && original.all { it.isDefault && it.language == "en" })
        assertEquals("English original", original.first().displayName)
        assertTrue(audio.filter { it.isDefault }.all { it.trackType == AudioTrackType.Original })
        val dubbed = audio.filter { it.trackType == AudioTrackType.Dubbed }
        assertTrue(dubbed.isNotEmpty() && dubbed.none { it.isDefault })
        assertTrue(dubbed.any { it.language == "de" } && dubbed.any { it.language == "zh-Hans" })
        val codecs = audio.map { it.codecName }.toSet()
        assertTrue("opus" in codecs && codecs.any { it.startsWith("mp4a") }, "$codecs")
    }

    @Test
    fun ac8HdrVideoWithoutHdrFormatsHasNoHdrStreams() = runTest {
        // The visionOS client returns only SDR formats for this HDR video; the HDR itags/codec strings are covered
        // by StreamMapperTest.ac8HdrOnlyForHdrItags.
        val fixture = FixtureSupport.source("video-hdr")
        val streams = fixture.source.streams(VideoId("LXb3EKWsInQ")).success()
        assertTrue(streams.video.isNotEmpty())
        assertTrue(streams.video.none { it.isHdr })
        assertTrue(streams.video.any { it.fps == 60 })
    }

    @Test
    fun ac12LiveStreamExposesManifestOnly() = runTest {
        val fixture = FixtureSupport.source("video-live")
        val streams = fixture.source.streams(VideoId("ROboUHfPUrU")).success()
        assertTrue(streams.isLive)
        assertNull(streams.duration)
        val hls = assertNotNull(streams.hlsUrl)
        assertTrue(hls.startsWith("https://manifest.googlevideo.com/"))
        // Live audio/video segments are DASH (OTF-like) streams that need a manifest: excluded.
        assertTrue(streams.video.isEmpty() && streams.audio.isEmpty())
        assertTrue(assertNotNull(streams.expiresAt) > Instant.fromEpochSeconds(1_700_000_000))
    }

    @Test
    fun ac7UpcomingPremiereSetsIsUpcoming() = runTest {
        val fixture = FixtureSupport.source("video-upcoming")
        val details = fixture.source.videoDetails(VideoId("YLrybIli73I")).success()
        assertTrue(details.isUpcoming)
        assertEquals("UCLA_DiR1FfKNvjuUpBHmylQ", details.video.channel.id?.value)
        assertEquals("NASA", details.video.channel.name)
        assertTrue(details.video.title.contains("Northrop Grumman"))
        assertEquals(Instant.fromEpochSeconds(1_795_965_900), details.video.publishedAt)
        assertFalse(details.video.isLive)
        assertTrue(details.video.thumbnails.isNotEmpty())
    }

    @Test
    fun ac20MissingVideoIsNotFound() = runTest {
        val fixture = FixtureSupport.source("video-missing")
        val error = fixture.source.videoDetails(VideoId("aaaaaaaaaaa")).failure()
        assertEquals(UnavailableReason.NotFound, (error as AppError.Unavailable).reason)
        assertFalse("://" in error.message)
    }

    @Test
    fun ac20AgeGatedVideoIsAgeRestrictedNotNotFound() = runTest {
        // visionOS answers LOGIN_REQUIRED "Sign in to confirm your age", which NewPipe v0.27.1 reports as a plain
        // ContentNotAvailableException; the app showed "This content was not found" for it.
        val fixture = FixtureSupport.source("video-age-restricted")
        val id = VideoId("eEJ0fZ11P9c")
        listOf(fixture.source.videoDetails(id).failure(), fixture.source.streams(id).failure()).forEach { error ->
            assertEquals(UnavailableReason.AgeRestricted, (error as AppError.Unavailable).reason, "$error")
        }
    }
}
