package tv.telvy.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamModelsTest {
    private val signed = "https://rr1---sn-abc.googlevideo.com/videoplayback?sig=SIGVALUE&pot=POTVALUE&ip=1.2.3.4"

    private fun info(headers: Map<String, String> = emptyMap()) = StreamInfo(
        videoId = VideoId("dQw4w9WgXcQ"),
        video = listOf(VideoStream(signed, VideoCodec.VP9, 1920, 1080, 30, 1_000_000, false, "video/webm", itag = 248)),
        audio = listOf(
            AudioStream(signed, "opus", 160_000, "en", true, "audio/webm", trackId = "en.4", displayName = "English"),
        ),
        subtitles = listOf(SubtitleTrack("https://www.youtube.com/api/timedtext?fmt=vtt&sig=SIGVALUE", "en", false)),
        hlsUrl = signed,
        dashUrl = signed,
        requestHeaders = headers,
    )

    @Test
    fun ac37StreamModelToStringContainsNoUrl() {
        val text = info(mapOf("User-Agent" to "UA-SECRET-VALUE")).toString()
        assertFalse("://" in text, text)
        assertFalse("SIGVALUE" in text, text)
        assertFalse("POTVALUE" in text, text)
        assertFalse("1.2.3.4" in text, text)
        assertFalse("UA-SECRET-VALUE" in text, text)
        assertTrue("User-Agent" in text, text)
        assertTrue("itag=248" in text && "trackId=en.4" in text, text)
    }

    @Test
    fun ac38RequestHeadersAcceptOnlyUserAgentRefererOrigin() {
        val accepted = mapOf("user-agent" to "ua", "REFERER" to "https://www.youtube.com", "Origin" to "https://x.y")
        assertEquals(accepted, info(accepted).requestHeaders)
        listOf("Authorization", "Cookie", "Proxy-Authorization", "X-Goog-Visitor-Id", "Host").forEach { name ->
            assertFailsWith<IllegalArgumentException>(name) { info(mapOf(name to "v")) }
        }
        assertFailsWith<IllegalArgumentException> { info(mapOf("User-Agent" to "ua\r\nCookie: x")) }
    }

    @Test
    fun ac38MutatingTheCallersCollectionsAfterConstructionHasNoEffect() {
        val headers = mutableMapOf("User-Agent" to "ua")
        val video = info().video.toMutableList()
        val created = info(headers).copy(video = video)
        headers["Cookie"] = "SID=secret"
        video.clear()
        assertEquals(mapOf("User-Agent" to "ua"), created.requestHeaders)
        assertEquals(1, created.video.size)
        assertEquals(created, created.copy())
        assertEquals(created.hashCode(), created.copy().hashCode())
    }
}
