package tv.telvy.player.api

import tv.telvy.player.testing.PlayerFixtures
import kotlin.test.Test
import kotlin.test.assertEquals

class RequestHeaderPolicyTest {
    @Test
    fun ac38HeadersOnlyForTheStreamsOwnHost() {
        val item = PlayerFixtures.itemWithHeaders()
        val host = PlayerFixtures.STREAM_HOST
        assertEquals(item.headers, RequestHeaderPolicy.headersFor(item, "https://$host/videoplayback?range=0-100"))
        assertEquals(item.headers, RequestHeaderPolicy.headersFor(item, "https://${host.uppercase()}:443/x"))
        listOf(
            "https://www.youtube.com/api/timedtext?fmt=vtt",
            "https://i.ytimg.com/vi/x/hq.jpg",
            "https://$host.evil.example/x",
            "https://evil.example/$host/x",
            "http://$host/videoplayback",
            "https://user@$host/x",
        ).forEach { url -> assertEquals(emptyMap(), RequestHeaderPolicy.headersFor(item, url), url) }
        val withoutHeaders = PlayerFixtures.vodItem()
        assertEquals(emptyMap(), RequestHeaderPolicy.headersFor(withoutHeaders, "https://$host/videoplayback"))
    }
}
