@file:Suppress("InjectDispatcher", "RedundantSuspendModifier", "UnreachableCode", "MagicNumber")

package tv.telvy.player.mpv

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.model.AudioStream
import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.SubtitleTrack
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.model.VideoId
import tv.telvy.core.model.VideoStream
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.player.api.MediaMetadata
import tv.telvy.player.api.PlaybackItem
import java.io.IOException
import java.util.Collections

/** Generated media (player/mpv/fixtures/generate.sh test) served by a Ktor MockEngine on two hosts (AC-13). */
internal class FixtureServer {
    enum class Mode { Ok, Forbidden, Gone, Reset, ServerError }

    @Volatile
    var mode: Mode = Mode.Ok

    /** Per-path overrides: path prefix → handler (redirect tests). */
    val routes: MutableMap<String, MockRequestHandleScope.(HttpRequestData) -> HttpResponseData> =
        Collections.synchronizedMap(mutableMapOf())

    val requests: MutableList<HttpRequestData> = Collections.synchronizedList(mutableListOf())

    val engine = MockEngine { request ->
        requests += request
        val path = request.url.encodedPath
        routes.entries.firstOrNull { path.startsWith(it.key) }?.let { return@MockEngine it.value(this, request) }
        val name = request.url.parameters["f"] ?: return@MockEngine respond("", HttpStatusCode.NotFound)
        if (!name.endsWith(".vtt")) {
            when (mode) {
                Mode.Forbidden -> return@MockEngine respond("", HttpStatusCode.Forbidden)
                Mode.Gone -> return@MockEngine respond("", HttpStatusCode.Gone)
                Mode.Reset -> throw IOException("Connection reset")
                Mode.ServerError -> return@MockEngine respond("", HttpStatusCode.ServiceUnavailable)
                Mode.Ok -> Unit
            }
        }
        val bytes = fixture(name)
        val range = request.headers[HttpHeaders.Range]
        if (range == null) {
            respond(ByteReadChannel(bytes), HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "${bytes.size}"))
        } else {
            val (from, to) = range.removePrefix("bytes=").split('-').map { it.toLong() }
            if (from >= bytes.size) {
                respond("", HttpStatusCode.RequestedRangeNotSatisfiable)
            } else {
                val end = minOf(to, bytes.size - 1L)
                val slice = bytes.copyOfRange(from.toInt(), end.toInt() + 1)
                respond(
                    ByteReadChannel(slice),
                    HttpStatusCode.PartialContent,
                    headersOf(
                        HttpHeaders.ContentRange to listOf("bytes $from-$end/${bytes.size}"),
                        HttpHeaders.ContentLength to listOf("${slice.size}"),
                    ),
                )
            }
        }
    }

    fun client(): HttpClient = createHttpClient(engine, NetworkConfig(userAgent = "Telvy/Test", maxRetries = 0))

    companion object {
        const val STREAM_HOST = "rr1---sn-fixture.googlevideo.com"
        const val OTHER_STREAM_HOST = "rr2---sn-other.googlevideo.com"
        const val SUBTITLE_HOST = "www.youtube.com"
        const val SIG = "FIXTURESIGVALUE"
        const val POT = "FIXTUREPOTVALUE"
        val ITEM_HEADERS = mapOf("User-Agent" to "FixtureUserAgent/1.0", "Referer" to "https://www.youtube.com/")

        private val cache = mutableMapOf<String, ByteArray>()

        fun fixture(name: String): ByteArray = synchronized(cache) {
            cache.getOrPut(name) {
                requireNotNull(FixtureServer::class.java.getResourceAsStream("/fixtures/$name")) { name }.readBytes()
            }
        }

        fun streamUrl(name: String, host: String = STREAM_HOST): String =
            "https://$host/videoplayback?f=$name&sig=$SIG&pot=$POT"

        private fun video(name: String, codec: VideoCodec, height: Int) = VideoStream(
            url = streamUrl(name),
            codec = codec,
            width = height * 16 / 9,
            height = height,
            fps = 30,
            bitrate = height * 1000L,
            isHdr = false,
            mimeType = if (codec == VideoCodec.H264) "video/mp4" else "video/webm",
        )

        private fun audio(name: String, language: String, default: Boolean) = AudioStream(
            url = streamUrl(name),
            codecName = "opus",
            bitrate = 48_000,
            language = language,
            isDefault = default,
            mimeType = "audio/webm",
            trackId = "$language.${if (default) 4 else 3}",
            displayName = language,
        )

        val videoId = VideoId("fixture0001")

        fun streams(
            video: List<VideoStream> = listOf(
                video("av1-180p.webm", VideoCodec.AV1, 180),
                video("vp9-180p.webm", VideoCodec.VP9, 180),
                video("vp9-90p.webm", VideoCodec.VP9, 90),
                video("h264-180p.mp4", VideoCodec.H264, 180),
                video("h264-90p.mp4", VideoCodec.H264, 90),
            ),
            headers: Map<String, String> = emptyMap(),
        ) = StreamInfo(
            videoId = videoId,
            video = video,
            audio = listOf(audio("audio-en.webm", "en", true), audio("audio-de.webm", "de", false)),
            subtitles = listOf(
                SubtitleTrack(
                    "https://$SUBTITLE_HOST/api/timedtext?f=subtitles-en.vtt&sig=$SIG&lang=en",
                    "en",
                    isAutoGenerated = false,
                ),
            ),
            hlsUrl = null,
            dashUrl = null,
            requestHeaders = headers,
        )

        fun item(streams: StreamInfo = streams()) =
            PlaybackItem(videoId, streams, isLive = false, metadata = MediaMetadata("Fixture", null, null))

        /** One-codec item whose video is [name] (e.g. the solid-colour clip). */
        fun singleVideoItem(name: String, codec: VideoCodec = VideoCodec.VP9, height: Int = 180) =
            item(streams(video = listOf(video(name, codec, height))))
    }
}

internal object TestDispatchers : DispatcherProvider {
    override val main: CoroutineDispatcher get() = Dispatchers.Default
    override val io: CoroutineDispatcher get() = Dispatchers.IO
    override val default: CoroutineDispatcher get() = Dispatchers.Default
}

/** The Gradle-prepared runtime, or null (tests then skip with an explicit message, spec §4.7). */
internal val testRuntime: MpvRuntime? by lazy {
    (MpvRuntime.load() as? MpvLoadResult.Loaded)?.runtime
}

internal fun requireRuntime(): MpvRuntime {
    org.junit.Assume.assumeTrue(
        "No libmpv natives for this OS/arch (spec §4.7): engine tests run on macOS arm64/x64",
        testRuntime != null,
    )
    return testRuntime!!
}

/** A test controller: hwdec=no, ao=null, small chunks so playback keeps issuing range requests. */
internal fun testController(
    server: FixtureServer,
    chunkSize: Long = 16 * 1024,
    renderMode: RenderMode = RenderMode.Software,
): MpvPlayerController = requireRuntime().createController(
    httpClient = server.client(),
    dispatchers = TestDispatchers,
    renderMode = renderMode,
    userAgent = "Telvy/Test",
    profile = MpvOptions.Profile.Test,
    chunkSize = chunkSize,
)
