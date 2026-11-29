package tv.telvy.player.media3

import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.VideoCodec
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.SelectionResult
import tv.telvy.player.api.StreamSelector
import tv.telvy.player.api.SubtitlePreference
import tv.telvy.player.api.VideoQuality
import tv.telvy.player.api.VideoQualityPreference
import tv.telvy.player.api.audioTrackId
import tv.telvy.player.testing.FakeDecoderCapabilities
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** AC-3…AC-6, AC-17, AC-18: sources built for a selection and re-selection. */
@RunWith(AndroidJUnit4::class)
class MediaSourcesTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val prefs = PlaybackPreferences(allowSoftwareDecoding = true)

    private fun selection(item: PlaybackItem, prefs: PlaybackPreferences) =
        (StreamSelector.select(item, prefs, FakeDecoderCapabilities()) as SelectionResult.Success).selection

    @Test
    fun ac3FixedSelectionBuildsOneRepresentationWithEveryAttribute() = runWithPlayer { h ->
        val controller = h.newController()
        val item = Media3Fixtures.item(headers = Media3Fixtures.headers)
        val fixed = prefs.copy(
            codec = CodecPreference.Prefer(VideoCodec.H264),
            quality = VideoQualityPreference.Fixed(VideoQuality(240, 25, false)),
        )
        controller.load(item, fixed, playWhenReady = false)
        controller.awaitStatus(PlaybackStatus.Ready)
        val xml = h.manifests.single()
        val mpd = Mpd(xml)
        assertEquals("static", mpd.root.getAttribute("type"))
        assertEquals(2, mpd.adaptationSets().size)
        val video = mpd.representations("video").single()
        val stream = selection(item, fixed).video.single()
        assertEquals("avc1", video.getAttribute("codecs"))
        assertEquals("video/mp4", video.getAttribute("mimeType"))
        assertEquals(stream.bitrate.toString(), video.getAttribute("bandwidth"))
        assertEquals("426", video.getAttribute("width"))
        assertEquals("240", video.getAttribute("height"))
        assertEquals("25", video.getAttribute("frameRate"))
        val segmentBase = video.elements("SegmentBase").single()
        assertEquals("${stream.indexRange!!.first}-${stream.indexRange!!.last}", segmentBase.getAttribute("indexRange"))
        assertEquals(
            "${stream.initRange!!.first}-${stream.initRange!!.last}",
            segmentBase.elements("Initialization").single().getAttribute("range"),
        )
        assertEquals(listOf(stream.url), mpd.baseUrls("video"))
        val audio = mpd.representations("audio").single()
        assertEquals("mp4a.40.2", audio.getAttribute("codecs"))
        assertEquals("audio/mp4", audio.getAttribute("mimeType"))
        assertEquals(listOf(Media3Fixtures.url("audio_en.m4a")), mpd.baseUrls("audio"))
        // No header value in the MPD.
        Media3Fixtures.headers.values.forEach { assertFalse(xml.contains(it), "header value in MPD") }
        assertIs<DashMediaSource>(controller.lastSource!!.children().first())
    }

    @Test
    fun ac3AutoSelectionListsExactlyTheAbrCandidatesInOrderWithEscapedUrls() = runWithPlayer { h ->
        // A fixture URL with `&` and `"` must round-trip through the XML unchanged and cannot inject markup.
        val file = Media3Fixtures.videoFiles.first { it.codec == VideoCodec.VP9 && it.height == 144 }
        val tricky = Media3Fixtures.url(file.file) + "&x=\"/><BaseURL>https://evil.example/</BaseURL><a/b=\""
        h.upstream.routes[tricky] = Route.Bytes(Media3Fixtures.resource(file.file))
        val video = Media3Fixtures.videoFiles.map {
            if (it == file) Media3Fixtures.video(it, url = tricky) else Media3Fixtures.video(it)
        }
        val item = Media3Fixtures.item(video = video)
        val controller = h.newController()
        controller.load(item, prefs, playWhenReady = false)
        controller.awaitStatus(PlaybackStatus.Ready)
        val xml = h.manifests.single()
        assertTrue(xml.contains("&amp;x=&quot;/&gt;&lt;BaseURL&gt;"), "escaped")
        val mpd = Mpd(xml)
        val expected = selection(item, prefs)
        assertEquals(2, expected.video.size)
        assertEquals(expected.video.map { it.url }, mpd.baseUrls("video"))
        assertEquals(listOf(expected.audio!!.url), mpd.baseUrls("audio"))
        assertTrue(mpd.root.elements("BaseURL").none { it.textContent == "https://evil.example/" })
    }

    @Test
    fun ac4WithoutRangesMergesProgressiveVideoAndAudioPlusSideLoadedSubtitle() = runWithPlayer { h ->
        val item = Media3Fixtures.item(
            video = Media3Fixtures.videoFiles.map { Media3Fixtures.video(it, ranges = false) },
        )
        val controller = h.newController()
        controller.load(item, prefs.copy(subtitles = SubtitlePreference.Language("en")), playWhenReady = false)
        controller.awaitStatus(PlaybackStatus.Ready)
        val expected = selection(item, prefs)
        val children = controller.lastSource!!.children()
        assertEquals(3, children.size)
        children.forEach { assertIs<ProgressiveMediaSource>(it) }
        assertEquals(
            listOf(expected.video.first().url, expected.audio!!.url, Media3Fixtures.subtitleUrl),
            children.map { it.uri() },
        )
        assertTrue(h.manifests.isEmpty())
        // Off → no subtitle source.
        controller.setSubtitles(SubtitlePreference.Off)
        controller.awaitStatus(PlaybackStatus.Ready)
        assertEquals(2, controller.lastSource!!.children().size)
    }

    @Test
    fun ac4DashSourceGetsTheSideLoadedSubtitleToo() = runWithPlayer { h ->
        val controller = h.newController()
        controller.load(
            Media3Fixtures.item(),
            prefs.copy(subtitles = SubtitlePreference.Language("en")),
            playWhenReady = false
        )
        controller.awaitStatus(PlaybackStatus.Ready)
        val children = controller.lastSource!!.children()
        assertIs<DashMediaSource>(children[0])
        assertIs<ProgressiveMediaSource>(children[1])
        assertEquals(Media3Fixtures.subtitleUrl, children[1].uri())
        assertEquals(2, children.size)
    }

    private fun liveItem(hls: String?, dash: String?) = PlaybackItem(
        videoId = Media3Fixtures.videoId,
        streams = StreamInfo(Media3Fixtures.videoId, emptyList(), emptyList(), emptyList(), hls, dash),
        isLive = true,
        metadata = Media3Fixtures.metadata,
    )

    @Test
    fun ac5LivePrefersHlsThenDashWithoutQualities() = runWithPlayer { h ->
        val hls = "https://manifest.googlevideo.com/api/manifest/hls_variant/index.m3u8"
        val dash = "https://manifest.googlevideo.com/api/manifest/dash/mpd"
        val controller = h.newController()
        controller.load(liveItem(hls, dash), prefs, playWhenReady = false)
        assertIs<HlsMediaSource>(controller.lastSource)
        assertEquals(hls, controller.lastSource!!.uri())
        assertTrue(controller.state.value.tracks.qualities.isEmpty())
        controller.load(liveItem(null, dash), prefs, playWhenReady = false)
        assertIs<DashMediaSource>(controller.lastSource)
        assertEquals(dash, controller.lastSource!!.uri())
        assertTrue(controller.state.value.tracks.qualities.isEmpty())
        controller.stop()
        h.upstream.unknown.clear()
    }

    @Test
    fun ac6ReselectionRebuildsAtThePositionKeepingPlayWhenReady() = runWithPlayer { h ->
        val controller = h.newController()
        val item = Media3Fixtures.item()
        controller.load(item, prefs, playWhenReady = true)
        controller.awaitStatus(PlaybackStatus.Ready)
        controller.seekTo(3.seconds)
        assertTrue(Mpd(h.manifests.last()).representations("video").all { it.getAttribute("codecs") == "vp9" })

        suspend fun reselect(command: () -> Unit, check: (Mpd) -> Unit) {
            val before = controller.progress.value.position
            val count = h.manifests.size
            command()
            controller.awaitStatus(PlaybackStatus.Ready)
            assertTrue(controller.state.value.playWhenReady)
            assertTrue((controller.progress.value.position - before).absoluteValue <= 1.seconds)
            assertEquals(count + 1, h.manifests.size, "source rebuilt")
            check(Mpd(h.manifests.last()))
        }

        reselect({ controller.setCodecPreference(CodecPreference.Prefer(VideoCodec.H264)) }) { mpd ->
            assertTrue(mpd.representations("video").all { it.getAttribute("codecs") == "avc1" })
        }
        reselect({ controller.setVideoQuality(VideoQualityPreference.Fixed(VideoQuality(144, 25, false))) }) { mpd ->
            assertEquals(listOf("144"), mpd.representations("video").map { it.getAttribute("height") })
        }
        reselect({ controller.setAudio(AudioPreference.Language("de")) }) { mpd ->
            assertEquals(listOf(Media3Fixtures.url("audio_de.m4a")), mpd.baseUrls("audio"))
        }
        reselect({ controller.setSubtitles(SubtitlePreference.Language("en")) }) {
            assertEquals(Media3Fixtures.subtitleUrl, controller.lastSource!!.children().last().uri())
        }
        controller.pause()
    }

    @Test
    fun ac17SpeedAndVolumeReachExoPlayerAlsoFromLoad() = runWithPlayer { h ->
        val controller = h.newController()
        controller.load(Media3Fixtures.item(), prefs.copy(speed = 1.5f), playWhenReady = false)
        assertEquals(PlaybackParameters(1.5f, 1f), controller.exoPlayer.playbackParameters)
        controller.setSpeed(0.5f)
        assertEquals(PlaybackParameters(0.5f, 1f), controller.exoPlayer.playbackParameters)
        controller.setVolume(0.3f)
        assertEquals(0.3f, controller.exoPlayer.volume)
    }

    @Test
    fun ac18SetAudioPlaysTheGermanTrack() = runWithPlayer { h ->
        val controller = h.newController()
        val item = Media3Fixtures.item()
        controller.load(item, prefs, playWhenReady = false)
        controller.awaitStatus(PlaybackStatus.Ready)
        assertEquals(selection(item, prefs).tracks.audioTracks, controller.state.value.tracks.audioTracks)
        val de = Media3Fixtures.audio("de").audioTrackId
        controller.setAudio(AudioPreference.Track(de))
        val state = controller.state.first { it.status == PlaybackStatus.Ready && it.current?.audioTrack == de }
        assertEquals(listOf(Media3Fixtures.url("audio_de.m4a")), Mpd(h.manifests.last()).baseUrls("audio"))
        assertEquals(selection(item, prefs).tracks.audioTracks, state.tracks.audioTracks)
    }
}
