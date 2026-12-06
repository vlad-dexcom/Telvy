package tv.telvy.data.youtube.newpipe

import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.PoToken
import tv.telvy.data.youtube.api.PoTokenClient
import tv.telvy.data.youtube.api.PoTokenProvider
import tv.telvy.data.youtube.api.PoTokenResult
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.testing.FakeStreamDeobfuscator
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertFalse
import kotlin.test.fail
import kotlin.time.Clock
import kotlin.time.Instant
import org.schabi.newpipe.extractor.stream.AudioStream as NpAudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo as NpStreamInfo
import org.schabi.newpipe.extractor.stream.SubtitlesStream as NpSubtitlesStream
import org.schabi.newpipe.extractor.stream.VideoStream as NpVideoStream

internal fun <T> AppResult<T>.success(): T = when (this) {
    is AppResult.Success -> value
    is AppResult.Failure -> fail("Expected Success, got $error", (error as? AppError.Unknown)?.cause)
}

internal fun AppResult<*>.failure(): AppError = when (this) {
    is AppResult.Success -> fail("Expected Failure, got Success")
    is AppResult.Failure -> error
}

/** Values a fake [PoTokenProvider] returns; AC-35 checks they never reach a log. */
internal object TestTokens {
    const val VISITOR_DATA = "CgtWSVNJVE9SVEVTVDEyMw%3D%3D"
    const val PLAYER_TOKEN = "PLAYERTOKENtestvalue_0123456789abcdef"
    const val STREAMING_TOKEN = "STREAMINGTOKENtestvalue_0123456789abcdef"
    val all = listOf(VISITOR_DATA, PLAYER_TOKEN, STREAMING_TOKEN)

    fun result(expiresAt: Instant = Instant.fromEpochSeconds(4_000_000_000)) =
        PoTokenResult(VISITOR_DATA, PoToken(PLAYER_TOKEN), PoToken(STREAMING_TOKEN), expiresAt)
}

/** Counts calls; returns [result] (tokens by default). */
internal class FakePoTokenProvider(
    var result: () -> AppResult<PoTokenResult> = { AppResult.Success(TestTokens.result()) },
) : PoTokenProvider {
    val calls = AtomicInteger()
    val clients = mutableListOf<PoTokenClient>()
    val invalidations = AtomicInteger()

    override suspend fun poToken(videoId: VideoId, client: PoTokenClient): AppResult<PoTokenResult> {
        calls.incrementAndGet()
        clients += client
        return result()
    }

    override suspend fun invalidate() {
        invalidations.incrementAndGet()
    }
}

/**
 * AC-35: every test that extends this runs with `Log.minLevel = Verbose` and a [RecordingLogSink]; afterwards no entry
 * may contain a googlevideo URL, `pot=`/`sig=`, a PoToken/visitorData value or a response body.
 */
abstract class LogCheckingTest {
    protected val logs = RecordingLogSink()
    private var previousSink = Log.sink
    private var previousLevel = Log.minLevel

    @BeforeTest
    fun installLogSink() {
        previousSink = Log.sink
        previousLevel = Log.minLevel
        Log.sink = logs
        Log.minLevel = LogLevel.Verbose
    }

    @AfterTest
    fun ac35NoSecretsInLogs() {
        Log.sink = previousSink
        Log.minLevel = previousLevel
        logs.entries.forEach { entry ->
            val texts = listOf(entry.message) +
                generateSequence(entry.throwable) { it.cause }.map { it.message.orEmpty() }.toList()
            texts.forEach { text ->
                ForbiddenInLogs.forEach { forbidden ->
                    assertFalse(text.contains(forbidden, ignoreCase = true), "Log entry contains '$forbidden': $text")
                }
                assertFalse(text.contains("\"responseContext\""), "Log entry contains a response body: $text")
                assertFalse(text.length > MAX_LOG_LENGTH, "Log entry is suspiciously long (body?): ${text.take(200)}")
            }
        }
    }

    private companion object {
        const val MAX_LOG_LENGTH = 1_000
        val ForbiddenInLogs = listOf("googlevideo.com", "pot=", "sig=") + TestTokens.all
    }
}

/** NewPipe objects for mapper/cache tests. */
internal object NewPipeData {
    const val VIDEO_ID = "dQw4w9WgXcQ"
    const val CHANNEL_ID = "UCuAXFkgsw1L7xaCfnd5JJOw"
    const val EXPIRE = 1_900_000_000L

    fun streamUrl(itag: Int, extra: String = "", expire: Long = EXPIRE) =
        "https://rr1---sn-test.googlevideo.com/videoplayback?expire=$expire&itag=$itag&c=VISIONOS&n=abc$extra"

    fun videoStream(
        itag: Int,
        codec: String,
        format: MediaFormat? = MediaFormat.WEBM,
        delivery: DeliveryMethod = DeliveryMethod.PROGRESSIVE_HTTP,
        url: String = streamUrl(itag),
    ): NpVideoStream {
        val item = ItagItem(itag, ItagItem.ItagType.VIDEO_ONLY, format, "1080p", 30).apply {
            setCodec(codec)
            setWidth(1920)
            setHeight(1080)
            setBitrate(2_000_000)
            setInitStart(0)
            setInitEnd(219)
            setIndexStart(220)
            setIndexEnd(999)
            setContentLength(12_345_678)
        }
        return NpVideoStream.Builder()
            .setId(itag.toString())
            .setContent(url, true)
            .setMediaFormat(format)
            .setDeliveryMethod(delivery)
            .setIsVideoOnly(true)
            .setResolution("1080p")
            .setItagItem(item)
            .build()
    }

    @Suppress("LongParameterList")
    fun audioStream(
        itag: Int,
        trackId: String? = null,
        type: AudioTrackType? = null,
        locale: Locale? = null,
        format: MediaFormat? = MediaFormat.WEBMA_OPUS,
        url: String = streamUrl(itag),
    ): NpAudioStream {
        val item = ItagItem(itag, ItagItem.ItagType.AUDIO, format, 160_000).apply {
            setCodec("opus")
            setBitrate(160_000)
            setContentLength(3_000_000)
        }
        return NpAudioStream.Builder()
            .setId(itag.toString())
            .setContent(url, true)
            .setMediaFormat(format)
            .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
            .setAverageBitrate(160_000)
            .setAudioTrackId(trackId)
            .setAudioTrackName(trackId?.let { "Track $it" })
            .setAudioTrackType(type)
            .setAudioLocale(locale)
            .setItagItem(item)
            .build()
    }

    fun subtitle(url: String, language: String = "en", auto: Boolean = false): NpSubtitlesStream =
        NpSubtitlesStream.Builder()
            .setId(language)
            .setContent(url, true)
            .setMediaFormat(MediaFormat.TTML)
            .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
            .setLanguageCode(language)
            .setAutoGenerated(auto)
            .build()

    @Suppress("LongParameterList")
    fun streamInfo(
        id: String = VIDEO_ID,
        video: List<NpVideoStream> = listOf(videoStream(248, "vp9")),
        audio: List<NpAudioStream> = listOf(audioStream(251)),
        type: StreamType = StreamType.VIDEO_STREAM,
        hls: String? = null,
        related: List<InfoItem> = emptyList(),
    ): NpStreamInfo = NpStreamInfo(
        ServiceList.YouTube.serviceId,
        "https://www.youtube.com/watch?v=$id",
        "https://www.youtube.com/watch?v=$id",
        type,
        id,
        "Title $id",
        0,
    ).apply {
        setUploaderUrl("https://www.youtube.com/channel/$CHANNEL_ID")
        setUploaderName("Channel")
        setDuration(213)
        setVideoOnlyStreams(video)
        setAudioStreams(audio)
        hls?.let(::setHlsUrl)
        setRelatedItems(related)
    }

    fun streamItem(url: String, uploaderUrl: String? = "https://www.youtube.com/channel/$CHANNEL_ID") =
        StreamInfoItem(ServiceList.YouTube.serviceId, url, "Item", StreamType.VIDEO_STREAM).apply {
            setUploaderUrl(uploaderUrl)
            setUploaderName("Channel")
        }
}

/** Configurable [NewPipeGateway]; counts calls per method. */
@Suppress("TooManyFunctions")
internal class FakeGateway : NewPipeGateway {
    val calls = mutableListOf<String>()
    var onStreamInfo: (VideoId) -> NpStreamInfo = { NewPipeData.streamInfo(it.value) }
    var onSearch: (
        String,
        SearchFilter,
        Page?
    ) -> SearchPage = { _, _, _ -> SearchPage(emptyList(), null, null, false) }
    var onPlaylistItems: (PlaylistId, Page) -> ItemsPage<StreamInfoItem> = { _, _ -> ItemsPage(emptyList(), null) }
    var onKiosk: (String, Page?) -> ItemsPage<StreamInfoItem> = { _, _ -> ItemsPage(emptyList(), null) }
    var onAny: () -> Unit = {}

    private fun record(call: String) {
        synchronized(calls) { calls += call }
        onAny()
    }

    fun count(prefix: String) = synchronized(calls) { calls.count { it.startsWith(prefix) } }

    override fun search(query: String, filter: SearchFilter, page: Page?): SearchPage {
        record("search")
        return onSearch(query, filter, page)
    }

    override fun suggestions(query: String): List<String> {
        record("suggestions")
        return listOf("a")
    }

    override fun streamInfo(id: VideoId): NpStreamInfo {
        record("streamInfo")
        return onStreamInfo(id)
    }

    override fun channel(id: ChannelId): ChannelData {
        record("channel")
        throw UnsupportedOperationException("channel")
    }

    override fun channelTab(id: ChannelId, tab: ChannelTab, page: Page?): ItemsPage<InfoItem> {
        record("channelTab")
        throw UnsupportedOperationException("channelTab")
    }

    override fun playlist(id: PlaylistId): PlaylistInfo {
        record("playlist")
        throw UnsupportedOperationException("playlist")
    }

    override fun playlistItems(id: PlaylistId, page: Page): ItemsPage<StreamInfoItem> {
        record("playlistItems")
        return onPlaylistItems(id, page)
    }

    override fun kiosk(kioskId: String, page: Page?): ItemsPage<StreamInfoItem> {
        record("kiosk:$kioskId")
        return onKiosk(kioskId, page)
    }

    override fun setLocale(languageTag: String, country: String) {
        record("setLocale:$languageTag:$country")
    }

    override fun visionOsUserAgent(): String = "com.google.visionos.youtube/test"
}

@Suppress("LongParameterList")
internal fun sourceWith(
    gateway: NewPipeGateway,
    provider: PoTokenProvider = FakePoTokenProvider(),
    dispatchers: DispatcherProvider,
    clock: Clock,
    config: NewPipeConfig = FixtureSupport.defaultConfig,
    bridge: PoTokenBridge = PoTokenBridge(provider, config.poTokenTimeout),
) = NewPipeYouTubeSource(gateway, bridge, provider, config, dispatchers, clock, FakeStreamDeobfuscator())
