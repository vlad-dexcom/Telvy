package tv.telvy.player.media3

import android.net.Uri
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** AC-7: header replacement and per-hop redirect validation of [StreamDataSource] over a fake upstream. */
@RunWith(AndroidJUnit4::class)
class StreamDataSourceTest {
    private val upstream = FakeUpstream()
    private val hops = mutableListOf<Pair<String, Map<String, String>>>()
    private val item = Media3Fixtures.item(headers = Media3Fixtures.headers)
    private val source = StreamDataSource(upstream, { item }, { url, headers -> hops += url to headers })

    private val streamUrl = Media3Fixtures.url("h264_144.mp4")
    private val otherHost = "https://rr9---sn-other.googlevideo.com/videoplayback?x=1"
    private val payload = byteArrayOf(1, 2, 3)

    private fun open(url: String, headers: Map<String, String> = emptyMap()): ByteArray {
        source.open(DataSpec.Builder().setUri(Uri.parse(url)).setHttpRequestHeaders(headers).build())
        return try {
            DataSourceUtil.readToEnd(source)
        } finally {
            source.close()
        }
    }

    @Test
    fun ac7ReplacesIncomingHeadersWithThePolicyHeaders() {
        upstream.routes[streamUrl] = Route.Bytes(payload)
        upstream.routes[Media3Fixtures.subtitleUrl] = Route.Bytes(payload)
        open(streamUrl, mapOf("Authorization" to "Bearer x", "User-Agent" to "evil"))
        open(Media3Fixtures.subtitleUrl, mapOf("Cookie" to "a=b"))
        assertEquals(listOf(Media3Fixtures.headers, emptyMap()), upstream.requests.map { it.second })
        assertEquals(upstream.requests.toList(), hops)
    }

    @Test
    fun ac7CrossHostRedirectDropsHeadersAndRedirectBackRestoresThem() {
        val back = Media3Fixtures.url("h264_240.mp4")
        upstream.routes[streamUrl] = Route.Redirect(otherHost, 302)
        upstream.routes[otherHost] = Route.Redirect(back, 307)
        upstream.routes[back] = Route.Bytes(payload)
        assertTrue(open(streamUrl).contentEquals(payload))
        assertEquals(listOf(streamUrl, otherHost, back), upstream.requests.map { it.first })
        assertEquals(
            listOf(Media3Fixtures.headers, emptyMap(), Media3Fixtures.headers),
            upstream.requests.map { it.second }
        )
        // Each hop recorded exactly once, with what was sent.
        assertEquals(upstream.requests.toList(), hops)
    }

    @Test
    fun ac7RedirectToHttpFailsWithoutContactingIt() {
        val http = "http://rr9---sn-other.googlevideo.com/videoplayback"
        upstream.routes[streamUrl] = Route.Redirect(http, 301)
        upstream.routes[http] = Route.Bytes(payload)
        assertFailsWith<HttpDataSource.CleartextNotPermittedException> { open(streamUrl) }
        assertEquals(listOf(streamUrl), upstream.requests.map { it.first })
        assertEquals(1, hops.size)
    }

    @Test
    fun ac7RedirectWithUserInfoOrUnparsableLocationFails() {
        val userInfo = "https://user:pw@rr9---sn-other.googlevideo.com/x"
        upstream.routes[streamUrl] = Route.Redirect(userInfo, 302)
        assertFailsWith<HttpDataSource.HttpDataSourceException> { open(streamUrl) }
        upstream.routes[streamUrl] = Route.Redirect("https://exa mple.com/%%", 303)
        assertFailsWith<HttpDataSource.HttpDataSourceException> { open(streamUrl) }
        assertEquals(listOf(streamUrl, streamUrl), upstream.requests.map { it.first })
    }

    @Test
    fun ac7SixthRedirectFails() {
        val chain = (0..6).map { Media3Fixtures.url("h264_144.mp4", itag = it) }
        chain.zipWithNext().forEach { (from, to) -> upstream.routes[from] = Route.Redirect(to, 308) }
        upstream.routes[chain.last()] = Route.Bytes(payload)
        // 5 redirects are followed…
        assertTrue(open(chain[1]).contentEquals(payload))
        upstream.requests.clear()
        hops.clear()
        // …the 6th is not.
        val error = assertFailsWith<HttpDataSource.HttpDataSourceException> { open(chain[0]) }
        assertTrue(error.message!!.contains("Too many redirects"))
        assertEquals(chain.dropLast(1), upstream.requests.map { it.first })
        assertEquals(6, hops.size)
    }

    @Test
    fun ac7NonHttpsDataSpecFailsBeforeTheUpstream() {
        listOf("http://$STREAM/x", "file:///etc/passwd", "https:///nohost", "https://u@$STREAM/x").forEach { url ->
            assertFailsWith<HttpDataSource.HttpDataSourceException>(url) { open(url) }
        }
        assertTrue(upstream.requests.isEmpty())
        assertTrue(hops.isEmpty())
    }

    private companion object {
        const val STREAM = Media3Fixtures.STREAM_HOST
    }
}
