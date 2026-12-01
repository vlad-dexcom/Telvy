package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.extractor.stream.Frameset
import org.schabi.newpipe.extractor.stream.StreamType
import tv.telvy.core.common.AppError
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.youtube.api.ContentItem
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import tv.telvy.core.model.AudioTrackType as TelvyAudioTrackType

@Suppress("TooManyFunctions")
class StreamMapperTest : LogCheckingTest() {
    private val ua = "com.google.visionos.youtube/test"

    private fun map(info: org.schabi.newpipe.extractor.stream.StreamInfo, potExpiry: Instant? = null) =
        StreamMapper.streamInfo(info, ua, potExpiry)

    @Test
    fun ac8CodecsMapFromCodecStringsAndUnknownCodecsAreDropped() {
        val info = NewPipeData.streamInfo(
            video = listOf(
                NewPipeData.videoStream(401, "av01.0.12M.08", MediaFormat.MPEG_4),
                NewPipeData.videoStream(248, "vp9"),
                NewPipeData.videoStream(303, "vp09.00.41.08"),
                NewPipeData.videoStream(137, "avc1.640028", MediaFormat.MPEG_4),
                NewPipeData.videoStream(999, "hev1.1.6.L93.B0", MediaFormat.MPEG_4),
                NewPipeData.videoStream(398, "av01.0.05M.08", MediaFormat.MPEG_4, DeliveryMethod.DASH),
            ),
        )
        val streams = map(info).video
        assertEquals(listOf(VideoCodec.AV1, VideoCodec.VP9, VideoCodec.VP9, VideoCodec.H264), streams.map { it.codec })
        val av1 = streams.first()
        assertEquals("video/mp4", av1.mimeType)
        assertEquals(401, av1.itag)
        assertEquals(0L..219L, av1.initRange)
        assertEquals(220L..999L, av1.indexRange)
        assertEquals(12_345_678L, av1.contentLength)
        assertEquals(1920 to 1080, av1.width to av1.height)
        assertEquals(30, av1.fps)
        assertEquals(2_000_000L, av1.bitrate)
    }

    @Test
    fun ac8HdrOnlyForHdrItags() {
        val info = NewPipeData.streamInfo(
            video = listOf(
                NewPipeData.videoStream(337, "vp09.02.51.10.01.09.16.09.00"),
                NewPipeData.videoStream(336, "vp9"),
                NewPipeData.videoStream(701, "av01.0.12M.10.0.110.09.16.09.0", MediaFormat.MPEG_4),
                NewPipeData.videoStream(401, "av01.0.12M.10", MediaFormat.MPEG_4),
                NewPipeData.videoStream(400, "av01.0.12M.08", MediaFormat.MPEG_4),
                NewPipeData.videoStream(315, "vp9"),
                NewPipeData.videoStream(248, "vp09.00.40.08"),
            ),
        )
        val hdr = map(info).video.associate { it.itag to it.isHdr }
        assertEquals(
            mapOf<Int?, Boolean>(
                337 to true,
                336 to true,
                701 to true,
                401 to false,
                400 to false,
                315 to false,
                248 to false
            ),
            hdr
        )
    }

    @Test
    fun ac9AudioTracksDefaultAndDescriptive() {
        val tracks = NewPipeData.streamInfo(
            audio = listOf(
                NewPipeData.audioStream(251, "en.4", AudioTrackType.ORIGINAL, Locale.forLanguageTag("en")),
                NewPipeData.audioStream(
                    140,
                    "en.4",
                    AudioTrackType.ORIGINAL,
                    Locale.forLanguageTag("en"),
                    MediaFormat.M4A
                ),
                NewPipeData.audioStream(251, "de.3", AudioTrackType.DUBBED, Locale.forLanguageTag("de")),
                NewPipeData.audioStream(251, "en.2", AudioTrackType.DESCRIPTIVE, Locale.forLanguageTag("en-US")),
                NewPipeData.audioStream(251, "fr.1", AudioTrackType.SECONDARY, Locale.forLanguageTag("fr")),
            ),
        )
        val audio = map(tracks).audio
        assertEquals(listOf(true, true, false, false, false), audio.map { it.isDefault })
        assertEquals(
            listOf(
                TelvyAudioTrackType.Original,
                TelvyAudioTrackType.Original,
                TelvyAudioTrackType.Dubbed,
                TelvyAudioTrackType.Descriptive,
                TelvyAudioTrackType.Secondary
            ),
            audio.map { it.trackType },
        )
        assertEquals(listOf("en", "en", "de", "en-US", "fr"), audio.map { it.language })
        assertEquals(listOf("audio/webm", "audio/mp4"), audio.take(2).map { it.mimeType })
        assertEquals("Track de.3", audio[2].displayName)
        // A video with a single track (no track info): its streams are the default.
        assertTrue(map(NewPipeData.streamInfo()).audio.single().isDefault)
    }

    @Test
    fun ac11UnknownMediaFormatIsDroppedWithoutLoggingTheUrl() {
        val info = NewPipeData.streamInfo(
            video = listOf(NewPipeData.videoStream(248, "vp9"), NewPipeData.videoStream(9_999, "vp9", format = null)),
            audio = listOf(NewPipeData.audioStream(8_888, format = null), NewPipeData.audioStream(251)),
        )
        val streams = map(info)
        assertEquals(listOf(248), streams.video.map { it.itag })
        assertEquals(listOf(251), streams.audio.map { it.itag })
        val drops = logs.entries.filter { "unknown media format" in it.message }
        assertEquals(2, drops.size)
        assertTrue(drops.all { "://" !in it.message && ("9999" in it.message || "8888" in it.message) })
    }

    @Test
    fun ac11HeadersFollowTheStreamingClient() {
        val visionOs = map(NewPipeData.streamInfo())
        assertEquals(mapOf("User-Agent" to ua), visionOs.requestHeaders)
        val webUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?expire=1900000000&itag=248&c=WEB&n=x"
        val web =
            map(
                NewPipeData.streamInfo(
                    video = listOf(NewPipeData.videoStream(248, "vp9", url = webUrl)),
                    audio = emptyList()
                )
            )
        assertEquals(
            mapOf("Origin" to "https://www.youtube.com", "Referer" to "https://www.youtube.com/"),
            web.requestHeaders
        )
        val other = "https://rr1---sn-test.googlevideo.com/videoplayback?expire=1900000000&itag=248&c=TVHTML5&n=x"
        assertEquals(
            emptyMap(),
            map(
                NewPipeData.streamInfo(
                    video = listOf(NewPipeData.videoStream(248, "vp9", url = other)),
                    audio = emptyList()
                )
            )
                .requestHeaders,
        )
    }

    @Test
    fun ac12NoPlayableStreamIsUnsupported() = runTest {
        val gateway = FakeGateway().apply {
            onStreamInfo = { NewPipeData.streamInfo(it.value, video = emptyList(), audio = emptyList()) }
        }
        val source =
            sourceWith(
                gateway,
                dispatchers = TestDispatcherProvider(StandardTestDispatcher(testScheduler)),
                clock = FakeClock()
            )
        val error = source.streams(VideoId(NewPipeData.VIDEO_ID)).failure()
        assertEquals(UnavailableReason.Unsupported, (error as AppError.Unavailable).reason)
        // OTF/post-live DASH streams alone are not playable either.
        val otf = NewPipeData.streamInfo(
            video = listOf(NewPipeData.videoStream(248, "vp9", delivery = DeliveryMethod.DASH)),
            audio = emptyList(),
        )
        assertTrue(runCatching { map(otf) }.exceptionOrNull() is NoPlayableStreamsException)
        // A manifest alone (live) is enough.
        val live = NewPipeData.streamInfo(
            video = emptyList(),
            audio = emptyList(),
            hls = "https://manifest.googlevideo.com/x"
        )
        assertEquals("https://manifest.googlevideo.com/x", map(live).hlsUrl)
    }

    @Test
    fun ac13ExpiresAtIsCappedByThePoTokenExpiry() {
        val info = NewPipeData.streamInfo(
            video = listOf(
                NewPipeData.videoStream(248, "vp9", url = NewPipeData.streamUrl(248, expire = 1_900_000_500))
            ),
            audio = listOf(NewPipeData.audioStream(251, url = NewPipeData.streamUrl(251, expire = 1_900_000_100))),
        )
        assertEquals(Instant.fromEpochSeconds(1_900_000_100), map(info).expiresAt)
        assertEquals(
            Instant.fromEpochSeconds(1_800_000_000),
            map(info, Instant.fromEpochSeconds(1_800_000_000)).expiresAt
        )
        assertEquals(
            Instant.fromEpochSeconds(1_900_000_100),
            map(info, Instant.fromEpochSeconds(1_999_999_999)).expiresAt
        )
    }

    @Test
    fun ac10SubtitleUrlsAreRewrittenToVttAndForeignUrlsDropped() {
        val info = NewPipeData.streamInfo().apply {
            setSubtitles(
                listOf(
                    NewPipeData.subtitle("https://www.youtube.com/api/timedtext?v=x&lang=en&fmt=srv3&sig=s"),
                    NewPipeData.subtitle("https://www.youtube.com/api/timedtext?v=x&lang=de", "de", auto = true),
                    NewPipeData.subtitle("https://evil.example/api/timedtext?v=x", "fr"),
                ),
            )
        }
        val subtitles = map(info).subtitles
        assertEquals(listOf("en", "de"), subtitles.map { it.language })
        assertEquals(listOf(false, true), subtitles.map { it.isAutoGenerated })
        assertEquals("https://www.youtube.com/api/timedtext?v=x&lang=en&sig=s&fmt=vtt", subtitles[0].url)
        assertEquals("https://www.youtube.com/api/timedtext?v=x&lang=de&fmt=vtt", subtitles[1].url)
    }

    @Test
    fun ac18InvalidItemsAreDroppedAndUnknownValuesBecomeNull() {
        val valid = NewPipeData.streamItem("https://www.youtube.com/watch?v=dQw4w9WgXcQ").apply {
            setViewCount(-1)
            setDuration(-1)
            setThumbnails(
                listOf(
                    Image("//i.ytimg.com/vi/x/hq.jpg", -1, -1, Image.ResolutionLevel.UNKNOWN),
                    Image("http://i.ytimg.com/vi/x/hq.jpg", 90, 120, Image.ResolutionLevel.LOW),
                    Image("https://i.ytimg.com/vi/x/max.jpg", 720, 1280, Image.ResolutionLevel.HIGH),
                ),
            )
        }
        val items = listOf(
            valid,
            NewPipeData.streamItem("https://www.youtube.com/watch?v=short"),
            NewPipeData.streamItem("https://www.youtube.com/watch?v=dQw4w9WgXcQ", uploaderUrl = null),
            NewPipeData.streamItem("https://example.com/watch?v=dQw4w9WgXcQ"),
            ChannelInfoItem(ServiceList.YouTube.serviceId, "https://www.youtube.com/@handle", "Handle only"),
            ChannelInfoItem(
                ServiceList.YouTube.serviceId,
                "https://www.youtube.com/channel/UCuAXFkgsw1L7xaCfnd5JJOw",
                "C"
            )
                .apply {
                    setSubscriberCount(-1)
                    setStreamCount(-1)
                },
            PlaylistInfoItem(ServiceList.YouTube.serviceId, "https://www.youtube.com/playlist?list=!", "Bad"),
            PlaylistInfoItem(
                ServiceList.YouTube.serviceId,
                "https://www.youtube.com/playlist?list=PL2MI040U_GXobmpXtTwBF7oHBGT5BETSD",
                "P"
            )
                .apply { setStreamCount(-1) },
        )
        val mapped = NewPipeMapper.contentItems(items)
        assertEquals(3, mapped.size)
        val video = (mapped[0] as ContentItem.VideoItem).video
        assertNull(video.viewCount)
        assertNull(video.duration)
        val urls = video.thumbnails.map { it.url }
        assertEquals(listOf("https://i.ytimg.com/vi/x/hq.jpg", "https://i.ytimg.com/vi/x/max.jpg"), urls)
        assertEquals(0 to 0, video.thumbnails[0].width to video.thumbnails[0].height)
        val channel = mapped[1] as ContentItem.ChannelItem
        assertNull(channel.channel.subscriberCount)
        assertNull(channel.videoCount)
        assertNull((mapped[2] as ContentItem.PlaylistItem).playlist.videoCount)
        assertTrue(logs.entries.filter { "Dropped" in it.message }.all { "://" !in it.message })
    }

    @Test
    fun ac7DescriptionHtmlBecomesPlainText() {
        val html = "Line 1<br>Line <b>2</b> &amp; more<br><a href=\"https://example.com/very/long/path\">" +
            "https://example.com/very/lo...</a> <a href=\"https://www.youtube.com/hashtag/tag\">#tag</a>"
        val text = NewPipeMapper.plainText(Description(html, Description.Type.HTML))
        assertEquals("Line 1\nLine 2 & more\nhttps://example.com/very/long/path #tag", text)
        assertFalse("<" in text)
    }

    private fun frameset(vararg urls: String, width: Int = 160, perPage: Int = 5, count: Int = 25, every: Int = 2000) =
        Frameset(urls.toList(), width, width * 9 / 16, count, every, perPage, perPage)

    /** progressive-seek AC-16: levels, grid, frame size and duration are mapped; bad final URLs drop their level. */
    @Test
    fun progressiveSeekAc16StoryboardLevelsAreMappedAndUnsafeUrlsDropTheirLevel() {
        val sheet = "https://i.ytimg.com/sb/${NewPipeData.VIDEO_ID}/storyboard3_L2/M0.jpg?sqp=x&sigh=rs%24S"
        val info = NewPipeData.streamInfo().apply {
            previewFrames = listOf(
                frameset(sheet, sheet.replace("M0", "M1"), count = 50),
                frameset("https://i.ytimg.com/sb/L1/M0.jpg", width = 80, perPage = 10, count = 100),
                // Filled-in template whose host is no longer YouTube's (`$L`/`$M` carried a host part).
                frameset(sheet, "https://i.ytimg.com.evil.example/sb/M1.jpg", count = 50),
                frameset("https://i.ytimg.com@evil.example/sb/M0.jpg"),
                frameset("http://i.ytimg.com/sb/M0.jpg"),
                frameset("https://evil.example/sb/M0.jpg"),
                // More frames than the sheets hold.
                frameset(sheet, count = 26),
            )
        }
        val levels = map(info).storyboard!!.levels
        assertEquals(listOf(80, 160), levels.map { it.frameWidth })
        val l2 = levels[1]
        assertEquals(listOf(sheet, sheet.replace("M0", "M1")), l2.urls)
        assertEquals(listOf(90, 5, 5, 50), listOf(l2.frameHeight, l2.columns, l2.rows, l2.frameCount))
        assertEquals(2.seconds, l2.frameDuration)
        assertEquals(10 to 10, levels[0].columns to levels[0].rows)
        assertTrue(logs.entries.none { "ytimg" in it.message || "evil" in it.message })
    }

    /** progressive-seek AC-16: no preview frames (or none valid) → no storyboard; live items get none. */
    @Test
    fun progressiveSeekAc16NoPreviewFramesMeansNoStoryboard() {
        assertNull(map(NewPipeData.streamInfo()).storyboard)
        val bad = NewPipeData.streamInfo().apply { previewFrames = listOf(frameset("https://evil.example/M0.jpg")) }
        assertNull(map(bad).storyboard)
        val live = NewPipeData.streamInfo(type = StreamType.LIVE_STREAM, hls = "https://manifest.googlevideo.com/x")
            .apply { previewFrames = listOf(frameset("https://i.ytimg.com/sb/M0.jpg")) }
        assertNull(map(live).storyboard)
    }
}
