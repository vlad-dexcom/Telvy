@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.app

import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.dearrow.DeArrowService
import tv.telvy.data.dearrow.createDeArrowHttpClient
import tv.telvy.data.ryd.RydService
import tv.telvy.data.ryd.createRydHttpClient
import tv.telvy.data.sponsorblock.SponsorBlockService
import tv.telvy.data.sponsorblock.createSponsorBlockHttpClient
import tv.telvy.data.thirdparty.api.BrandingThumbnail
import tv.telvy.data.thirdparty.testing.FakeSponsorBlockCategories
import tv.telvy.data.thirdparty.testing.RecordingEngine
import tv.telvy.data.thirdparty.testing.ThirdPartyFixtures
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** third-party AC-5 (privacy over 50 seeded IDs + the fixture ID) and AC-6 (all toggles off: no request, no client). */
class ThirdPartyPrivacyTest {
    private val ids: List<VideoId> = run {
        val alphabet = ('A'..'Z') + ('a'..'z') + ('0'..'9') + '-' + '_'
        val random = Random(20261129)
        val generated = List(48) { VideoId(String(CharArray(11) { alphabet[random.nextInt(alphabet.size)] })) }
        generated + VideoId("a-b_c-d_e-f") + VideoId("_-_-_-_-_-_") + ThirdPartyFixtures.videoId
    }

    private class Services(scope: TestScope) {
        private val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val settings = MapSettings()
        val clients = mutableListOf<String>()

        /** Every lookup bucket contains the requested video with one segment, so that the ping has a UUID. */
        val sponsorBlock = RecordingEngine({ request ->
            if (request.url.encodedPath.startsWith("/api/skipSegments/")) {
                val bucket = current?.let {
                    """[{"videoID":"$it","segments":[{"category":"sponsor","actionType":"skip",""" +
                        """"segment":[1.0,2.0],"UUID":"${"0".repeat(64)}"}]}]"""
                }
                respond(
                    bucket ?: "[]",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            } else {
                respondOk()
            }
        }, dispatcher)
        val deArrow = RecordingEngine({ respond("{}", HttpStatusCode.OK) }, dispatcher)
        val ryd = RecordingEngine({
            respond("""{"id":"$current","likes":1,"dislikes":2}""", HttpStatusCode.OK)
        }, dispatcher)
        var current: String? = null
        private val config = NetworkConfig(userAgent = "Telvy/test", maxRetries = 0)
        private val dispatchers = TestDispatcherProvider(dispatcher)
        private val clock = FakeClock()

        val segments = SponsorBlockService(
            httpClient = {
                clients += "sponsorblock"
                createSponsorBlockHttpClient(config, sponsorBlock.engine)
            },
            settings = settings,
            categories = FakeSponsorBlockCategories(),
            dispatchers = dispatchers,
            clock = clock,
            scope = scope.backgroundScope,
        )
        val branding = DeArrowService(
            httpClient = {
                clients += "dearrow"
                createDeArrowHttpClient(config, deArrow.engine)
            },
            settings = settings,
            dispatchers = dispatchers,
            clock = clock,
            scope = scope.backgroundScope,
        )
        val votes = RydService(
            httpClient = {
                clients += "ryd"
                createRydHttpClient(config, ryd.engine)
            },
            settings = settings,
            dispatchers = dispatchers,
            clock = clock,
            scope = scope.backgroundScope,
        )
    }

    @Test
    fun ac5HashPrefixRequestsNeverCarryTheIdTheHashOrALongerPrefix() = runTest {
        tv.telvy.core.common.Log.sink = RecordingLogSink()
        val services = Services(this)
        services.settings.set(AppSettings.SponsorBlockSendViews, true)
        services.settings.set(AppSettings.DeArrowEnabled, true)
        runCurrent()
        for (id in ids) {
            services.current = id.value
            services.segments.segments(id)
            services.segments.reportSkipped(id, Segment(1.seconds, 2.seconds, SegmentCategory.Sponsor))
            runCurrent()
            services.branding.branding(id)
        }
        val prefixRequests = services.sponsorBlock.requests + services.deArrow.requests
        assertEquals(ids.size, services.sponsorBlock.requests.count { it.url.encodedPath.contains("skipSegments") })
        assertEquals(ids.size, services.sponsorBlock.requests.count { it.url.encodedPath.contains("viewedVideo") })
        assertEquals(ids.size, services.deArrow.requests.size)
        val sent = prefixRequests.map(::everythingSent)
        for (id in ids) {
            val hash = sha256Hex(id.value)
            val forbidden = listOf(id.value, hash, hash.uppercase(), hash.take(5), hash.take(5).uppercase())
            sent.forEach { text -> forbidden.forEach { assertFalse(it in text, "request contains $it for $id") } }
        }

        // The full ID leaves only through RYD and DeArrow thumbnail URLs, and only while their toggles are on.
        assertTrue(services.ryd.requests.isEmpty())
        ids.forEach { assertNull(services.votes.votes(it)) }
        ids.forEach { assertNull(services.branding.thumbnailUrl(it, BrandingThumbnail.Frame(1.seconds))) }
        assertTrue(services.ryd.requests.isEmpty())
        services.settings.set(AppSettings.ReturnDislikeEnabled, true)
        services.settings.set(AppSettings.DeArrowThumbnailsEnabled, true)
        runCurrent()
        for (id in ids) {
            services.current = id.value
            assertEquals(2L, services.votes.votes(id)?.dislikes)
            assertTrue(id.value in checkNotNull(services.branding.thumbnailUrl(id, BrandingThumbnail.Frame(1.seconds))))
        }
        assertEquals(ids.size, services.ryd.requests.size)
        services.ryd.requests.zip(ids).forEach { (request, id) -> assertTrue(id.value in everythingSent(request)) }
    }

    @Test
    fun ac6WithEveryToggleOffNothingIsRequestedAndNoClientIsCreated() = runTest {
        tv.telvy.core.common.Log.sink = RecordingLogSink()
        val services = Services(this)
        services.settings.set(AppSettings.SponsorBlockEnabled, false)
        services.settings.set(AppSettings.SponsorBlockSendViews, true)
        services.settings.set(AppSettings.DeArrowThumbnailsEnabled, true)
        runCurrent()
        val id = ThirdPartyFixtures.videoId
        assertEquals(emptyList(), services.segments.segments(id))
        services.segments.reportSkipped(id, Segment(1.seconds, 2.seconds, SegmentCategory.Sponsor))
        assertNull(services.votes.votes(id))
        assertNull(services.branding.branding(id))
        assertNull(services.branding.thumbnailUrl(id, BrandingThumbnail.Frame(1.seconds)))
        runCurrent()
        assertTrue(services.sponsorBlock.requests.isEmpty())
        assertTrue(services.deArrow.requests.isEmpty())
        assertTrue(services.ryd.requests.isEmpty())
        assertEquals(emptyList(), services.clients)
    }

    /** URL (raw and percent-decoded), every header value and the body of [request]. */
    private fun everythingSent(request: HttpRequestData): String {
        val url = request.url.toString()
        val body = when (val content = request.body) {
            is TextContent -> content.text
            is OutgoingContent.ByteArrayContent -> content.bytes().decodeToString()
            else -> ""
        }
        val headers = (request.headers.entries() + request.body.headers.entries()).flatMap { it.value }
        return listOf(url, url.decodeURLQueryComponent(), body, headers.joinToString("\n")).joinToString("\n")
    }

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it) }

    private class MapSettings : Settings {
        private val values = MutableStateFlow<Map<String, Any?>>(emptyMap())

        @Suppress("UNCHECKED_CAST")
        override fun <T> observe(key: SettingKey<T>): Flow<T> =
            values.map { (it[key.name] ?: key.default) as T }.distinctUntilChanged()

        @Suppress("UNCHECKED_CAST")
        override suspend fun <T> get(key: SettingKey<T>): T = (values.value[key.name] ?: key.default) as T

        override suspend fun <T> set(key: SettingKey<T>, value: T) {
            values.value += key.name to value
        }

        override suspend fun reset(key: SettingKey<*>) {
            values.value -= key.name
        }
    }
}
