package tv.telvy.player.api

import tv.telvy.core.model.AudioStream
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.model.VideoStream
import tv.telvy.player.testing.FakeDecoderCapabilities
import tv.telvy.player.testing.FakePlayerController
import tv.telvy.player.testing.PlayerFixtures
import tv.telvy.player.testing.PlayerFixtures.video
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamSelectorTest {
    private val prefs = PlayerFixtures.preferences

    private fun select(
        prefs: PlaybackPreferences = this.prefs,
        decoders: DecoderCapabilities = AllHardware,
        item: PlaybackItem = PlayerFixtures.vodItem(),
    ): Selection = assertIs<SelectionResult.Success>(StreamSelector.select(item, prefs, decoders)).selection

    private fun item(video: List<VideoStream>, audio: List<AudioStream> = PlayerFixtures.audioStreams) =
        PlayerFixtures.vodItem(PlayerFixtures.streamInfo(video = video, audio = audio))

    private fun decoders(video: (VideoCodec, Int) -> DecoderSupport) =
        FakeDecoderCapabilities(video = { codec, _, height, _, _ -> video(codec, height) })

    @Test
    fun ac6AutoPicksHighestPlayableHeightThenHardwareThenCodecOrder() {
        // All equal: AV1 wins by codec order.
        assertEquals(VideoCodec.AV1, select().codec)
        // AV1 only up to 1080, VP9 up to 2160 → VP9 has the higher height.
        val av1Limited = decoders { codec, h ->
            if (codec == VideoCodec.AV1 && h > 1080) DecoderSupport.Unsupported else DecoderSupport.Hardware
        }
        assertEquals(VideoCodec.VP9, select(decoders = av1Limited).codec)
        // Same height: hardware H264 beats software AV1/VP9.
        val swModern = decoders { codec, _ ->
            if (codec == VideoCodec.H264) DecoderSupport.Hardware else DecoderSupport.Software
        }
        assertEquals(VideoCodec.H264, select(decoders = swModern).codec)
        // VP9 beats H264 at equal height and support.
        val noAv1 = decoders { codec, _ ->
            if (codec == VideoCodec.AV1) DecoderSupport.Unsupported else DecoderSupport.Hardware
        }
        assertEquals(VideoCodec.VP9, select(decoders = noAv1).codec)
    }

    @Test
    fun ac7SoftwareOnlyCodecsNeedAllowSoftwareDecodingAndUnsupportedIsNeverSelected() {
        val av1Software = decoders { codec, height ->
            when (codec) {
                VideoCodec.AV1 -> DecoderSupport.Software
                VideoCodec.VP9 -> DecoderSupport.Unsupported
                VideoCodec.H264 -> if (height <= 1080) DecoderSupport.Hardware else DecoderSupport.Unsupported
            }
        }
        val tv = select(prefs.copy(allowSoftwareDecoding = false), av1Software)
        assertEquals(VideoCodec.H264, tv.codec)
        assertEquals(listOf(VideoCodec.H264), tv.tracks.codecs)
        val desktop = select(prefs.copy(allowSoftwareDecoding = true), av1Software)
        assertEquals(VideoCodec.AV1, desktop.codec) // 2160 in software beats 1080 in hardware
        assertTrue(desktop.video.none { it.codec == VideoCodec.VP9 })
        assertEquals(listOf(VideoCodec.AV1, VideoCodec.H264), desktop.tracks.codecs)
    }

    @Test
    fun ac8PreferSelectsCodecWithinCapEvenIfLowerElseAuto() {
        val h264Low = item(
            listOf(video(VideoCodec.VP9, 2160, 30), video(VideoCodec.H264, 720, 30)),
        )
        val preferred = select(prefs.copy(codec = CodecPreference.Prefer(VideoCodec.H264)), item = h264Low)
        assertEquals(VideoCodec.H264, preferred.codec)
        assertEquals(720, preferred.video.single().height)
        // AV1 not available → same as Auto.
        val fallback = select(prefs.copy(codec = CodecPreference.Prefer(VideoCodec.AV1)), item = h264Low)
        assertEquals(select(item = h264Low), fallback)
        // H264 exists only above the cap → Auto.
        val capped = prefs.copy(
            quality = VideoQualityPreference.Auto(480),
            codec = CodecPreference.Prefer(VideoCodec.H264),
        )
        val onlyHighH264 = item(listOf(video(VideoCodec.VP9, 480, 30), video(VideoCodec.H264, 1080, 30)))
        assertEquals(VideoCodec.VP9, select(capped, item = onlyHighH264).codec)
    }

    @Test
    fun ac9AutoCandidatesAreCappedAndSorted() {
        val streams = listOf(
            video(VideoCodec.VP9, 720, 30, bitrate = 1),
            video(VideoCodec.VP9, 1080, 30),
            video(VideoCodec.VP9, 720, 60),
            video(VideoCodec.VP9, 720, 30, bitrate = 5),
            video(VideoCodec.VP9, 2160, 60),
            video(VideoCodec.H264, 480, 30),
        )
        val selection = select(prefs.copy(quality = VideoQualityPreference.Auto(1080)), item = item(streams))
        assertEquals(VideoCodec.VP9, selection.codec)
        assertEquals(listOf(streams[1], streams[2], streams[3], streams[0]), selection.video)
        // Nothing fits the cap → lowest playable height.
        val low = select(prefs.copy(quality = VideoQualityPreference.Auto(240)), item = item(streams))
        val lowestFixture = select(prefs.copy(quality = VideoQualityPreference.Auto(240)))
        assertEquals(listOf(360), lowestFixture.video.map { it.height }.distinct())
        assertEquals(listOf(480), low.video.map { it.height })
    }

    @Test
    fun ac10FixedPicksExactThenSameHeightThenNearestLower() {
        fun fixed(height: Int, fps: Int) = prefs.copy(
            quality = VideoQualityPreference.Fixed(VideoQuality(height, fps, false)),
            codec = CodecPreference.Prefer(VideoCodec.VP9),
        )
        val exact = select(fixed(1080, 30)).video.single()
        assertEquals(Triple(VideoCodec.VP9, 1080, 30), Triple(exact.codec, exact.height, exact.fps))
        val only30 = item(listOf(video(VideoCodec.VP9, 1080, 30), video(VideoCodec.VP9, 720, 60)))
        assertEquals(1080 to 30, select(fixed(1080, 60), item = only30).video.single().let { it.height to it.fps })
        val gap = item(
            listOf(video(VideoCodec.VP9, 2160, 60), video(VideoCodec.VP9, 720, 60), video(VideoCodec.VP9, 480, 30)),
        )
        assertEquals(720, select(fixed(1440, 60), item = gap).video.single().height)
        // isHdr is part of the exact match: an SDR quality listed next to HDR stays selectable.
        val hdrAndSdr = prefs.copy(preferHdr = true, codec = CodecPreference.Prefer(VideoCodec.VP9))
        val sdr = select(hdrAndSdr.copy(quality = VideoQualityPreference.Fixed(VideoQuality(1080, 60, false))))
        assertEquals(Triple(1080, 60, false), sdr.video.single().let { Triple(it.height, it.fps, it.isHdr) })
        val hdr = select(hdrAndSdr.copy(quality = VideoQualityPreference.Fixed(VideoQuality(1080, 60, true))))
        assertEquals(Triple(1080, 60, true), hdr.video.single().let { Triple(it.height, it.fps, it.isHdr) })
    }

    @Test
    fun ac11HdrIsUsedOnlyWhenPreferredOrNoSdrExists() {
        val sdr = select(prefs.copy(quality = VideoQualityPreference.Auto()))
        assertTrue(sdr.video.none { it.isHdr })
        val hdr = select(prefs.copy(preferHdr = true))
        assertTrue(hdr.video.first().isHdr)
        assertEquals(2160 to 60, hdr.video.first().let { it.height to it.fps })
        val hdrOnly = item(listOf(video(VideoCodec.VP9, 1080, 30, hdr = true)))
        assertTrue(select(item = hdrOnly).video.single().isHdr)
        // Decoder without HDR support → SDR even when preferred.
        val noHdr = FakeDecoderCapabilities(video = { _, _, _, _, isHdr ->
            if (isHdr) DecoderSupport.Unsupported else DecoderSupport.Hardware
        })
        assertTrue(select(prefs.copy(preferHdr = true), noHdr).video.none { it.isHdr })
        // Across codecs at the same height/fps: HDR VP9 beats SDR AV1 when HDR is preferred, not otherwise.
        val mixed = item(listOf(video(VideoCodec.AV1, 2160, 60), video(VideoCodec.VP9, 2160, 60, hdr = true)))
        val hdrPreferred = select(prefs.copy(preferHdr = true), item = mixed)
        assertEquals(VideoCodec.VP9, hdrPreferred.codec)
        assertTrue(hdrPreferred.video.first().isHdr)
        assertEquals(VideoCodec.AV1, select(item = mixed).codec)
    }

    @Test
    fun ac12AudioFollowsPreferenceAndBestSupportedCodec() {
        assertEquals("en" to "opus", select().audio!!.let { it.language to it.codecName })
        val german = select(prefs.copy(audio = AudioPreference.Language("de-DE"))).audio!!
        assertEquals("de" to "opus", german.language to german.codecName)
        assertEquals("en", select(prefs.copy(audio = AudioPreference.Language("fr"))).audio!!.language)
        assertEquals("de", select(prefs.copy(audio = AudioPreference.Track(AudioTrackId("de.3")))).audio!!.language)
        val noOpus = FakeDecoderCapabilities(
            audio = { if (it == "opus") DecoderSupport.Unsupported else DecoderSupport.Hardware },
        )
        assertEquals("mp4a.40.2", select(decoders = noOpus).audio!!.codecName)
        // No default flag → first track.
        val noDefault = item(
            PlayerFixtures.videoStreams,
            PlayerFixtures.audioStreams.map { it.copy(isDefault = false) }.reversed(),
        )
        assertEquals("de", select(item = noDefault).audio!!.language)
        val none = FakeDecoderCapabilities(audio = { DecoderSupport.Unsupported })
        assertEquals(SelectionResult.NoPlayableAudio, StreamSelector.select(PlayerFixtures.vodItem(), prefs, none))
    }

    @Test
    fun ac13SubtitlesFollowPreference() {
        assertNull(select().subtitle)
        val en = select(prefs.copy(subtitles = SubtitlePreference.Language("en-US"))).subtitle!!
        assertEquals("en" to false, en.language to en.isAutoGenerated)
        val deAuto = select(prefs.copy(subtitles = SubtitlePreference.Language("de"))).subtitle!!
        assertEquals("de" to true, deAuto.language to deAuto.isAutoGenerated)
        val manualOnly = prefs.copy(subtitles = SubtitlePreference.Language("de", allowAutoGenerated = false))
        assertNull(select(manualOnly).subtitle)
        val track = select(prefs.copy(subtitles = SubtitlePreference.Track(SubtitleId("en:auto")))).subtitle!!
        assertEquals("en" to true, track.language to track.isAutoGenerated)
        assertNull(select(prefs.copy(subtitles = SubtitlePreference.Track(SubtitleId("fr:manual")))).subtitle)
        assertNull(select(prefs.copy(subtitles = SubtitlePreference.Language("fr"))).subtitle)
    }

    @Test
    fun ac14NoPlayableStreamsFailSelectionAndPutTheControllerIntoError() {
        val noVideo = FakeDecoderCapabilities(video = { _, _, _, _, _ -> DecoderSupport.Unsupported })
        assertEquals(SelectionResult.NoPlayableVideo, StreamSelector.select(PlayerFixtures.vodItem(), prefs, noVideo))
        val softwareOnly = FakeDecoderCapabilities(video = { _, _, _, _, _ -> DecoderSupport.Software })
        assertEquals(
            SelectionResult.NoPlayableVideo,
            StreamSelector.select(PlayerFixtures.vodItem(), prefs.copy(allowSoftwareDecoding = false), softwareOnly),
        )
        val noAudio = FakeDecoderCapabilities(audio = { DecoderSupport.Unsupported })
        listOf(noVideo, noAudio).forEach { decoders ->
            val controller = FakePlayerController(decoders)
            controller.load(PlayerFixtures.vodItem(), prefs)
            assertEquals(PlaybackStatus.Error, controller.state.value.status)
            assertIs<PlayerError.UnsupportedFormat>(controller.state.value.error)
        }
    }

    @Test
    fun ac15AvailableTracksAreDistinctOrderedAndUseSpecIds() {
        val streams = listOf(
            video(VideoCodec.H264, 720, 30),
            video(VideoCodec.VP9, 720, 30),
            video(VideoCodec.VP9, 1080, 30),
            video(VideoCodec.VP9, 720, 30, bitrate = 7),
            video(VideoCodec.VP9, 1080, 60),
            video(VideoCodec.VP9, 1080, 60, hdr = true),
        )
        val audio = PlayerFixtures.audioStreams + PlayerFixtures.audio("ja", "opus", 50_000, false, trackId = null)
        val tracks = select(prefs.copy(preferHdr = true), item = item(streams, audio)).tracks
        assertEquals(listOf(VideoCodec.VP9, VideoCodec.H264), tracks.codecs)
        assertEquals(
            listOf(
                VideoQuality(1080, 60, true),
                VideoQuality(1080, 60, false),
                VideoQuality(1080, 30, false),
                VideoQuality(720, 30, false),
            ),
            tracks.qualities,
        )
        assertEquals(listOf("en.4", "de.3", "ja"), tracks.audioTracks.map { it.id.value })
        assertEquals(listOf(true, false, false), tracks.audioTracks.map { it.isDefault })
        assertEquals("English original", tracks.audioTracks.first().displayName)
        assertEquals(listOf("en:manual", "en:auto", "de:auto"), tracks.subtitles.map { it.id.value })
        val unknownLanguage = PlayerFixtures.audio("x", "opus", 1, true, trackId = null).copy(language = null)
        assertEquals(AudioTrackId("und"), unknownLanguage.audioTrackId)
        val base = item(streams).streams
        val duplicated = PlayerFixtures.vodItem(base.copy(subtitles = base.subtitles + base.subtitles))
        assertEquals(3, select(item = duplicated).tracks.subtitles.size)
    }

    @Test
    fun ac16LiveSelectsNothingAndSelectionIsDeterministic() {
        val live = select(item = PlayerFixtures.liveItem())
        assertTrue(live.video.isEmpty())
        assertNull(live.audio)
        assertNull(live.codec)
        assertTrue(live.tracks.qualities.isEmpty())
        val first = select(prefs.copy(quality = VideoQualityPreference.Auto(1080)))
        repeat(5) { assertEquals(first, select(prefs.copy(quality = VideoQualityPreference.Auto(1080)))) }
        assertEquals(live, select(item = PlayerFixtures.liveItem()))
    }
}
