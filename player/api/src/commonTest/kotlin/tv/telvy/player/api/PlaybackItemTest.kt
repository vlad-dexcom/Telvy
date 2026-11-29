package tv.telvy.player.api

import tv.telvy.core.model.VideoCodec
import tv.telvy.player.testing.PlayerFixtures
import tv.telvy.player.testing.PlayerFixtures.SIG_VALUE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackItemTest {
    private val badUrls = listOf(
        "http://rr1.googlevideo.com/videoplayback",
        "file:///sdcard/video.mp4",
        "content://media/external/video/1",
        "/videoplayback?sig=x",
        "videoplayback",
        "https://user:pw@host.example/video",
        "",
    )

    @Test
    fun ac1EveryUrlFieldMustBeHttps() {
        val ok = PlayerFixtures.streamInfo()
        badUrls.forEach { bad ->
            val cases = listOf(
                "video" to { PlayerFixtures.vodItem(ok.copy(video = ok.video + ok.video[0].copy(url = bad))) },
                "audio" to { PlayerFixtures.vodItem(ok.copy(audio = ok.audio + ok.audio[0].copy(url = bad))) },
                "subtitle" to {
                    PlayerFixtures.vodItem(ok.copy(subtitles = ok.subtitles + ok.subtitles[0].copy(url = bad)))
                },
                "hlsUrl" to { PlayerFixtures.vodItem(ok.copy(hlsUrl = bad)) },
                "dashUrl" to { PlayerFixtures.vodItem(ok.copy(dashUrl = bad)) },
                "artworkUrl" to {
                    PlaybackItem(ok.videoId, ok, false, PlayerFixtures.metadata.copy(artworkUrl = bad))
                },
            )
            cases.forEach { (field, build) -> assertFailsWith<IllegalArgumentException>("$field=$bad") { build() } }
        }
        PlayerFixtures.vodItem(ok.copy(hlsUrl = "HTTPS://Manifest.Example:443/x.m3u8"))
    }

    @Test
    fun ac2OnlyUserAgentRefererOriginHeadersAreAccepted() {
        val accepted = mapOf("user-agent" to "ua", "REFERER" to "https://www.youtube.com/", "Origin" to "https://x.y")
        assertEquals(accepted, PlayerFixtures.vodItem(headers = accepted).headers)
        listOf("Authorization", "Cookie", "Proxy-Authorization", "authorization", "X-Goog-Visitor-Id", "Range")
            .forEach { name ->
                assertFailsWith<IllegalArgumentException>(name) { PlayerFixtures.vodItem(headers = mapOf(name to "v")) }
            }
        assertFailsWith<IllegalArgumentException> {
            PlayerFixtures.vodItem(headers = mapOf("User-Agent" to "ua\r\nCookie: a=b"))
        }
    }

    @Test
    fun ac2MutatingTheCallersCollectionsAfterConstructionHasNoEffect() {
        val headers = mutableMapOf("User-Agent" to "ua")
        val subtitles = PlayerFixtures.subtitles.toMutableList()
        val item = PlayerFixtures.vodItem(PlayerFixtures.streamInfo(subtitles = subtitles), headers = headers)
        headers["Authorization"] = "Bearer secret"
        subtitles += PlayerFixtures.subtitles[0].copy(url = "http://insecure.example/sub.vtt")
        assertEquals(mapOf("User-Agent" to "ua"), item.headers)
        assertEquals(PlayerFixtures.subtitles, item.streams.subtitles)
    }

    @Test
    fun ac2HeadersDefaultToStreamRequestHeaders() {
        val item = PlayerFixtures.itemWithHeaders()
        assertEquals(item.streams.requestHeaders, item.headers)
    }

    @Test
    fun ac3LiveNeedsManifestAndVodNeedsVideoAndAudio() {
        val streams = PlayerFixtures.streamInfo()
        assertFailsWith<IllegalArgumentException> {
            PlaybackItem(streams.videoId, streams, isLive = true, metadata = PlayerFixtures.metadata)
        }
        PlaybackItem(streams.videoId, streams.copy(dashUrl = "https://m.example/d.mpd"), true, PlayerFixtures.metadata)
        assertFailsWith<IllegalArgumentException> { PlayerFixtures.vodItem(streams.copy(video = emptyList())) }
        assertFailsWith<IllegalArgumentException> { PlayerFixtures.vodItem(streams.copy(audio = emptyList())) }
    }

    @Test
    fun ac4ToStringNeverRevealsUrlsTokensOrHeaderValues() {
        val headers = mapOf("User-Agent" to "UA-HEADER-VALUE", "Referer" to "https://referer.example/")
        val item = PlayerFixtures.vodItem(
            PlayerFixtures.streamInfo(
                hlsUrl = "https://m.example/hls?sig=$SIG_VALUE",
                dashUrl = "https://m.example/dash?pot=${PlayerFixtures.POT_VALUE}",
            ),
            headers = headers,
        )
        val prefs = PlayerFixtures.preferences.copy(subtitles = SubtitlePreference.Language("en"))
        val selection = (StreamSelector.select(item, prefs, AllHardware) as SelectionResult.Success).selection
        val state = PlayerState.Initial.copy(
            status = PlaybackStatus.Error,
            videoId = item.videoId,
            preferences = prefs,
            tracks = selection.tracks,
            current = CurrentFormat(VideoCodec.AV1, 3840, 2160, 59.94f, false, DecoderKind.Hardware, null, null),
            error = PlayerError.Network("GET ${PlayerFixtures.streamUrl(1)} failed"),
        )
        listOf(item.toString(), selection.toString(), state.toString(), item.metadata.toString()).forEach { text ->
            assertFalse("://" in text, text)
            assertFalse(SIG_VALUE in text, text)
            assertFalse(PlayerFixtures.POT_VALUE in text, text)
            headers.values.forEach { assertFalse(it in text, text) }
        }
        assertTrue("User-Agent" in item.toString())
    }

    @Test
    fun ac5PlayerErrorDetailIsSanitized() {
        val raw = "403 for https://rr1.googlevideo.com/videoplayback?sig=$SIG_VALUE&pot=X then " +
            "ftp://h/x Authorization: Bearer abc.def access_token=tok123"
        val errors = listOf(
            PlayerError.SourceExpired(raw),
            PlayerError.Network(raw),
            PlayerError.UnsupportedFormat(raw),
            PlayerError.Decoder(raw),
            PlayerError.Unknown(raw),
        )
        errors.forEach { error ->
            val detail = error.detail
            assertFalse("://" in detail, detail)
            assertFalse(SIG_VALUE in detail, detail)
            assertFalse("abc.def" in detail, detail)
            assertFalse("tok123" in detail, detail)
            assertTrue("[URL]" in detail && "403 for" in detail, detail)
            assertFalse("://" in error.toString())
        }
        assertEquals(PlayerError.Network(raw), PlayerError.Network(raw))
    }
}
