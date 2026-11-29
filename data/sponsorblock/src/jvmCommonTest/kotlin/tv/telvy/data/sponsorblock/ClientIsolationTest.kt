@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.sponsorblock

import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.LogLevel
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.settings.AppSettings
import tv.telvy.data.thirdparty.api.VideoIdHash
import tv.telvy.data.thirdparty.testing.RecordingEngine
import tv.telvy.data.thirdparty.testing.ThirdPartyFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class ClientIsolationTest {
    private fun envTest(block: suspend SponsorBlockEnv.(TestScope) -> Unit) = runTest {
        SponsorBlockEnv(this).block(this)
    }

    @Test
    fun ac8SetCookieIsNeverSentBack() = runTest {
        val engine = RecordingEngine({
            respond("[]", HttpStatusCode.OK, headersOf(HttpHeaders.SetCookie, "__cf_bm=abc; Path=/; Secure"))
        })
        createSponsorBlockHttpClient(SponsorBlockEnv.testConfig, engine.engine).use { client ->
            client.get("https://sponsor.ajay.app/api/skipSegments/abcd")
            client.get("https://sponsor.ajay.app/api/skipSegments/abcd")
        }
        assertEquals(2, engine.requests.size)
        engine.requests.forEach { assertNull(it.headers[HttpHeaders.Cookie]) }
    }

    @Test
    fun ac9OtherHostsAndPortsAreRejectedBeforeTheEngine() = runTest {
        val engine = RecordingEngine({ respondOk() })
        createSponsorBlockHttpClient(SponsorBlockEnv.testConfig, engine.engine).use { client ->
            listOf(
                "https://sponsor.ajay.app.evil.com/api/skipSegments/abcd",
                "https://evil.com/sponsor.ajay.app",
                "https://ajay.app/api/skipSegments/abcd",
                "https://returnyoutubedislikeapi.com/votes",
                "https://sponsor.ajay.app:8443/api/skipSegments/abcd",
            ).forEach { url -> assertFailsWith<ThirdPartyHostException>(url) { client.get(url) } }
            assertFailsWith<Exception> { client.get("http://sponsor.ajay.app/api/skipSegments/abcd") }
        }
        assertTrue(engine.requests.isEmpty())
    }

    @Test
    fun ac9RedirectToAnotherHostNeverReachesTheEngine() = runTest {
        val engine = RecordingEngine({ request ->
            if (request.url.host == "sponsor.ajay.app") {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://evil.com/steal"))
            } else {
                respondOk("[]")
            }
        })
        createSponsorBlockHttpClient(SponsorBlockEnv.testConfig, engine.engine).use { client ->
            assertFailsWith<ThirdPartyHostException> { client.get("https://sponsor.ajay.app/api/skipSegments/abcd") }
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
        createSponsorBlockHttpClient(SponsorBlockEnv.testConfig.copy(maxRetries = 1), engine.engine).use { client ->
            val start = testScheduler.currentTime
            assertEquals(HttpStatusCode.OK, client.get("https://sponsor.ajay.app/api/skipSegments/abcd").status)
            assertTrue(testScheduler.currentTime - start <= 61_000, "waited for Retry-After")
        }
        assertEquals(2, engine.requests.size)
    }

    /** AC-29: Verbose module logging with header logging requested; the factory forces HTTP logging off. */
    @Test
    fun ac29LogsContainNoVideoIdPrefixUuidOrUrl() = envTest { scope ->
        val video = ThirdPartyFixtures.videoId
        settings.set(AppSettings.SponsorBlockSendViews, true)
        service.segments(video)
        handler = { respondJson(synthetic("sponsorblock-edge.synthetic.json")) }
        service.segments(SponsorBlockEnv.synthetic)
        handler = { respond("boom", HttpStatusCode.InternalServerError) }
        service.reportSkipped(SponsorBlockEnv.synthetic, Segment(10.seconds, 80.seconds, SegmentCategory.Sponsor))
        scope.runCurrent()
        clock.advanceBy(7200.seconds)
        assertFailsWith<SponsorBlockStatusException> { service.segments(video) }
        handler = { respondJson("not json") }
        assertFailsWith<Exception> { service.segments(video) }
        handler = { respond("", HttpStatusCode.TooManyRequests) }
        service.segments(video)

        assertTrue(logs.entries.any { it.level == LogLevel.Warn }, "module logging was not active")
        assertFalse(logs.entries.any { it.tag == "HTTP" }, "HTTP logging must be off")
        val logged = logs.entries.joinToString("\n") { "${it.tag} ${it.message} ${it.throwable?.message.orEmpty()}" }
        val uuids = Regex(""""UUID":\s*"([^"]+)"""").findAll(
            ThirdPartyFixtures.sponsorBlockBucket() + synthetic("sponsorblock-edge.synthetic.json"),
        ).map { it.groupValues[1] }.toList()
        val forbidden = listOf(
            video.value,
            SponsorBlockEnv.synthetic.value,
            VideoIdHash.prefix(video),
            VideoIdHash.prefix(SponsorBlockEnv.synthetic),
            "sponsor.ajay.app",
            "skipSegments",
            "viewedVideoSponsorTime",
        ) + uuids
        forbidden.forEach { assertFalse(it in logged, "log contains $it") }
    }
}
