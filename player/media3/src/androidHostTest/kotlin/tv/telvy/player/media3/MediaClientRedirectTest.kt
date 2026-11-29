package tv.telvy.player.media3

import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import tv.telvy.core.network.createMediaOkHttpClient
import tv.telvy.player.api.PlayerError
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** AC-29: redirects with the real media client from :core:network; responses come from a test interceptor. */
@RunWith(AndroidJUnit4::class)
class MediaClientRedirectTest {
    private val seen = mutableListOf<Request>()
    private val responses = mutableMapOf<String, (Request) -> Response>()
    private val client = createMediaOkHttpClient().newBuilder()
        .addInterceptor(
            Interceptor { chain ->
                val request = chain.request()
                seen += request
                val respond = responses[request.url.toString()] ?: error("no socket in tests: unknown URL")
                respond(request)
            },
        )
        .build()
    private val item = Media3Fixtures.item(headers = Media3Fixtures.headers)
    private val source = StreamDataSource(OkHttpDataSource.Factory(client), { item })

    private val first = Media3Fixtures.url("h264_144.mp4")
    private val second = "https://rr9---sn-other.googlevideo.com/videoplayback?itag=1"

    private fun response(request: Request, code: Int, headers: Map<String, String> = emptyMap(), body: String = "") =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("x")
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .body(body.toResponseBody("application/octet-stream".toMediaType()))
            .build()

    private fun read(url: String): ByteArray {
        source.open(DataSpec(Uri.parse(url)))
        return try {
            DataSourceUtil.readToEnd(source)
        } finally {
            source.close()
        }
    }

    @Test
    fun ac29RedirectsAreNotFollowedByOkHttpButHopByHopWithoutCookies() {
        responses[first] = { response(it, 302, mapOf("Location" to second, "Set-Cookie" to "SID=secret; Path=/")) }
        responses[second] = { response(it, 200, body = "media") }
        assertEquals("media", String(read(first)))
        assertEquals(listOf(first, second), seen.map { it.url.toString() })
        assertNull(seen[1].header("Cookie"))
        // Item headers went to the stream host only; the second (foreign) host got none of their values.
        assertEquals(Media3Fixtures.headers["Referer"], seen[0].header("Referer"))
        assertNull(seen[1].header("Referer"))
        assertTrue(seen[1].header("User-Agent") != Media3Fixtures.headers["User-Agent"])
    }

    @Test
    fun ac29HttpsLocationWithUserInfoIsNotRequested() {
        responses[first] = { response(it, 301, mapOf("Location" to "https://u:p@rr9---sn-other.googlevideo.com/")) }
        assertFailsWith<HttpDataSource.HttpDataSourceException> { read(first) }
        assertEquals(listOf(first), seen.map { it.url.toString() })
    }

    @Test
    fun ac29HttpLocationFailsAsNetworkErrorAndIsNeverRequested() {
        val http = "http://rr9---sn-other.googlevideo.com/videoplayback"
        responses[first] = { response(it, 307, mapOf("Location" to http)) }
        responses[http] = { response(it, 200, body = "cleartext") }
        val error = assertFailsWith<HttpDataSource.HttpDataSourceException> { read(first) }
        assertEquals(listOf(first), seen.map { it.url.toString() })
        val playback = ExoPlaybackException.createForSource(
            error,
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED
        )
        assertIs<PlayerError.Network>(playback.toPlayerError(item.streamHosts()))
    }
}
