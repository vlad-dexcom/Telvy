@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.dearrow

import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.LogLevel
import tv.telvy.core.model.VideoId
import tv.telvy.core.settings.AppSettings
import tv.telvy.data.thirdparty.api.BrandingThumbnail
import tv.telvy.data.thirdparty.api.VideoBrandingData
import tv.telvy.data.thirdparty.api.VideoIdHash
import tv.telvy.data.thirdparty.testing.RecordingEngine
import tv.telvy.data.thirdparty.testing.ThirdPartyFixtures
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Suppress("TooManyFunctions")
class DeArrowServiceTest {
    private val video = ThirdPartyFixtures.videoId
    private val neighbour = VideoId("dQw4w9WgXcQ")

    private fun envTest(enabled: Boolean = true, block: suspend DeArrowEnv.(TestScope) -> Unit) = runTest {
        DeArrowEnv(this).apply {
            if (enabled) settings.set(AppSettings.DeArrowEnabled, true)
            handler = { request ->
                if (request.url.encodedPath == "/api/branding/e102") {
                    respondJson(synthetic("dearrow-edge.synthetic.json"))
                } else {
                    respondJson(ThirdPartyFixtures.deArrowBucket())
                }
            }
        }.block(this)
    }

    /** Synthetic IDs are looked up through the synthetic bucket; the service only reads the entry of its own ID. */
    private suspend fun DeArrowEnv.edge(id: String): VideoBrandingData? {
        handler = { respondJson(synthetic("dearrow-edge.synthetic.json")) }
        return service.branding(VideoId(id))
    }

    @Test
    fun ac3LookupRequestsOnlyThePrefixPath() = envTest {
        service.branding(video)
        val request = requests.single()
        assertEquals(HttpMethod.Get, request.method)
        assertEquals("https://sponsor.ajay.app/api/branding/${VideoIdHash.prefix(video)}", request.url.toString())
        assertTrue(request.url.parameters.isEmpty())
    }

    @Test
    fun ac6DisabledByDefaultMakesNoRequestAndGivesNoThumbnailUrl() = envTest(enabled = false) { scope ->
        settings.set(AppSettings.DeArrowThumbnailsEnabled, true)
        scope.runCurrent()
        assertNull(service.branding(video))
        assertNull(service.thumbnailUrl(video, BrandingThumbnail.Frame(1.seconds)))
        assertTrue(requests.isEmpty())
        assertEquals(0, clientsCreated)
    }

    @Test
    fun ac19FixtureGivesOnlyTheTargetVideosBranding() = envTest {
        assertEquals(
            VideoBrandingData(
                video,
                "Sarah Colwill, a woman with Foreign Accent Syndrome | Tales from the Internet",
                BrandingThumbnail.Frame(54.760145.seconds),
            ),
            service.branding(video),
        )
        assertEquals(
            VideoBrandingData(
                neighbour,
                "Rick Astley - Never gonna give you up (official music video)",
                BrandingThumbnail.Frame(3.92349.seconds),
            ),
            service.branding(neighbour),
        )
        assertEquals(1, requests.size)
    }

    @Test
    fun ac20TitleRules() = envTest {
        val untrusted = edge("Untrusted01")
        assertNull(untrusted?.title)
        assertEquals(BrandingThumbnail.Frame(5.seconds), untrusted?.thumbnail)
        assertNull(edge("OriginalT01")?.title)
        assertEquals("iPhone Is great and new today >", edge("Markers0001")?.title)
        assertEquals("x".repeat(200), edge("LongTitle01")?.title)
        assertEquals("Locked title", edge("LockedNeg01")?.title)
        assertNull(edge("BlankTitle1")?.title)
    }

    @Test
    fun ac20CleanTitleRemovesControlAndBidiCharactersAndKeepsSurrogatePairsWhole() {
        assertEquals("a b", BrandingParser.cleanTitle("a\u0000\u001b\u202a\u2068 \t\r\nb\u0085"))
        assertEquals("> keep", BrandingParser.cleanTitle(" > keep"))
        assertEquals("a>b", BrandingParser.cleanTitle("a>b"))
        // Control and bidi characters are removed before the markers, so they cannot hide one.
        assertEquals("a word", BrandingParser.cleanTitle("a \u202E>word"))
        assertEquals("word", BrandingParser.cleanTitle("\u0007>word"))
        assertEquals("a word", BrandingParser.cleanTitle("a\u2066 >word"))
        assertNull(BrandingParser.cleanTitle("\u202e"))
        val emoji = "\uD83D\uDE00"
        assertEquals("x".repeat(199), BrandingParser.cleanTitle("x".repeat(199) + emoji + "tail"))
    }

    @Test
    fun ac21ThumbnailRules() = envTest {
        assertEquals(BrandingThumbnail.Original, edge("OriginalT01")?.thumbnail)
        assertEquals(BrandingThumbnail.Frame(12.5.seconds), edge("LockedNeg01")?.thumbnail)
        assertNull(edge("NegStamp001")?.thumbnail)
        assertEquals("Negative stamp", edge("NegStamp001")?.title)
        assertNull(edge("InfStamp001"))
        assertNull(edge("MissStamp01"))
        assertNull(edge("UntrThumb01"))
        assertNull(edge("NoBranding1"))
        assertEquals(BrandingThumbnail.Frame(12.5.seconds), edge("BlankTitle1")?.thumbnail)
    }

    @Test
    fun ac22ThumbnailUrlNeedsBothTogglesAndIsLocaleIndependent() = envTest { scope ->
        val frame = BrandingThumbnail.Frame(12.5.seconds)
        scope.runCurrent()
        assertNull(service.thumbnailUrl(video, frame))
        settings.set(AppSettings.DeArrowThumbnailsEnabled, true)
        settings.set(AppSettings.DeArrowEnabled, false)
        scope.runCurrent()
        assertNull(service.thumbnailUrl(video, frame))
        settings.set(AppSettings.DeArrowEnabled, true)
        scope.runCurrent()
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ru"))
            val url = Url(checkNotNull(service.thumbnailUrl(video, frame)))
            assertEquals("https", url.protocol.name)
            assertEquals("dearrow-thumb.ajay.app", url.host)
            assertEquals("/api/v1/getThumbnail", url.encodedPath)
            assertEquals(video.value, url.parameters["videoID"])
            assertEquals("12.5", url.parameters["time"])
            assertEquals("https://i.ytimg.com/vi/${video.value}/hqdefault.jpg", url.parameters["redirectUrl"])
            val precise = Url(checkNotNull(service.thumbnailUrl(video, BrandingThumbnail.Frame(54.760145.seconds))))
            assertEquals("54.76", precise.parameters["time"])
            assertEquals("3", Url(service.thumbnailUrl(video, BrandingThumbnail.Frame(3.seconds))!!).parameters["time"])
        } finally {
            Locale.setDefault(previous)
        }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun ac23CacheByPrefixForAnHour() = envTest {
        service.branding(video)
        service.branding(neighbour)
        clock.advanceBy(59.minutes)
        service.branding(video)
        assertEquals(1, requests.size)
        clock.advanceBy(1.minutes)
        service.branding(video)
        assertEquals(2, requests.size)
    }

    @Test
    fun ac23NotFoundIsCachedAndErrorsAreNot() = envTest {
        handler = { respondError(HttpStatusCode.NotFound) }
        assertNull(service.branding(video))
        assertNull(service.branding(video))
        assertEquals(1, requests.size)
        clock.advanceBy(61.minutes)
        listOf<Handler>(
            { respondError(HttpStatusCode.ServiceUnavailable) },
            { respondJson("[]") },
            { respondJson("{") },
            { respond(ByteArray(2 * 1024 * 1024 + 1)) },
            { respond(ByteReadChannel(ByteArray(2 * 1024 * 1024 + 1))) },
            { error("network down") },
        ).forEach {
            handler = it
            assertNull(service.branding(video))
        }
        handler = { respondJson(ThirdPartyFixtures.deArrowBucket()) }
        assertEquals(54.760145.seconds, (service.branding(video)?.thumbnail as BrandingThumbnail.Frame).timestamp)
        assertEquals(8, requests.size)
    }

    /**
     * AC-23: 20 simultaneous lookups for different prefixes never have more than 4 requests in the engine; callers that
     * join an in-flight lookup of the same prefix wait without a permit and without a request.
     */
    @Test
    fun ac23AtMostFourConcurrentRequestsAndSingleFlight() = envTest { scope ->
        val ids = generateIds(5_000).distinctBy { VideoIdHash.prefix(it) }.take(20)
        val gate = CompletableDeferred<Unit>()
        var inEngine = 0
        var maxInEngine = 0
        handler = {
            inEngine++
            maxInEngine = maxOf(maxInEngine, inEngine)
            gate.await()
            inEngine--
            respondError(HttpStatusCode.NotFound)
        }
        val calls = ids.map { scope.async { service.branding(it) } } +
            List(5) { scope.async { service.branding(ids.first()) } }
        scope.runCurrent()
        assertEquals(4, requests.size)
        gate.complete(Unit)
        calls.awaitAll()
        assertEquals(4, maxInEngine)
        assertEquals(20, requests.size)
        assertEquals(20, requests.map { it.url.encodedPath }.toSet().size)
    }

    @Test
    fun disablingDeArrowClearsTheCache() = envTest { scope ->
        service.branding(video)
        settings.set(AppSettings.DeArrowEnabled, false)
        scope.runCurrent()
        settings.set(AppSettings.DeArrowEnabled, true)
        scope.runCurrent()
        service.branding(video)
        assertEquals(2, requests.size)
    }

    @Test
    fun ac8SetCookieIsNeverSentBack() = runTest {
        val engine = RecordingEngine({ respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.SetCookie, "a=b")) })
        createDeArrowHttpClient(DeArrowEnv.config, engine.engine).use { client ->
            repeat(2) { client.get("https://sponsor.ajay.app/api/branding/abcd") }
        }
        assertEquals(2, engine.requests.size)
        engine.requests.forEach { assertNull(it.headers[HttpHeaders.Cookie]) }
    }

    @Test
    fun ac9OtherHostsAndCrossHostRedirectsNeverReachTheEngine() = runTest {
        val engine = RecordingEngine({ request ->
            if (request.url.host == "sponsor.ajay.app") {
                respond("", HttpStatusCode.TemporaryRedirect, headersOf(HttpHeaders.Location, "https://evil.com/x"))
            } else {
                respondOk()
            }
        })
        createDeArrowHttpClient(DeArrowEnv.config, engine.engine).use { client ->
            listOf(
                "https://sponsor.ajay.app.evil.com/api/branding/abcd",
                "https://evil.com/sponsor.ajay.app",
                "https://dearrow-thumb.ajay.app/api/v1/getThumbnail",
            ).forEach { assertFailsWith<ThirdPartyHostException>(it) { client.get(it) } }
            assertFailsWith<ThirdPartyHostException> { client.get("https://sponsor.ajay.app/api/branding/abcd") }
        }
        assertEquals(listOf("sponsor.ajay.app"), engine.requests.map { it.url.host })
    }

    /** Spec §3.2 rule 3: a 5xx `Retry-After` is ignored, so one retry waits at most the capped backoff. */
    @Test
    fun serverErrorRetryIgnoresRetryAfter() = runTest {
        var calls = 0
        val engine = RecordingEngine(
            {
                if (calls++ == 0) {
                    respond("", HttpStatusCode.ServiceUnavailable, headersOf(HttpHeaders.RetryAfter, "86400"))
                } else {
                    respondOk("{}")
                }
            },
            StandardTestDispatcher(testScheduler),
        )
        createDeArrowHttpClient(DeArrowEnv.config.copy(maxRetries = 1), engine.engine).use { client ->
            val start = testScheduler.currentTime
            assertEquals(HttpStatusCode.OK, client.get("https://sponsor.ajay.app/api/branding/abcd").status)
            assertTrue(testScheduler.currentTime - start <= 61_000, "waited for Retry-After")
        }
        assertEquals(2, engine.requests.size)
    }

    @Test
    fun ac29LogsContainNoVideoIdPrefixTitleOrUrl() = envTest {
        service.branding(video)
        edge("Markers0001")
        clock.advanceBy(120.minutes)
        handler = { respondError(HttpStatusCode.InternalServerError) }
        service.branding(video)
        handler = { respondJson("{") }
        service.branding(video)
        handler = { respondError(HttpStatusCode.TooManyRequests) }
        service.branding(video)
        assertTrue(logs.entries.any { it.level == LogLevel.Warn }, "module logging was not active")
        assertFalse(logs.entries.any { it.tag == "HTTP" }, "HTTP logging must be off")
        val logged = logs.entries.joinToString("\n") { "${it.message} ${it.throwable?.message.orEmpty()}" }
        listOf(
            video.value, neighbour.value, "Markers0001", VideoIdHash.prefix(video), "e102",
            "Sarah Colwill", "Rick Astley", "iPhone", "sponsor.ajay.app", "branding/",
        ).forEach { assertFalse(it in logged, "log contains $it") }
    }

    private fun generateIds(count: Int): List<VideoId> {
        val alphabet = ('A'..'Z') + ('a'..'z') + ('0'..'9') + '-' + '_'
        val random = kotlin.random.Random(7)
        return List(count) { VideoId(String(CharArray(11) { alphabet[random.nextInt(alphabet.size)] })) }
    }
}
