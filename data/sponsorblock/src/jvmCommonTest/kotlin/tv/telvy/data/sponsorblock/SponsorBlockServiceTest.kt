@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.sponsorblock

import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.VideoId
import tv.telvy.core.settings.AppSettings
import tv.telvy.data.thirdparty.api.VideoIdHash
import tv.telvy.data.thirdparty.testing.ThirdPartyFixtures
import tv.telvy.player.api.SegmentAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Suppress("TooManyFunctions")
class SponsorBlockServiceTest {
    private val video = ThirdPartyFixtures.videoId

    /** A video of the recorded bucket other than [video] (same prefix). */
    private val neighbour = VideoId("dQw4w9WgXcQ")

    private fun envTest(block: suspend SponsorBlockEnv.(TestScope) -> Unit) = runTest {
        SponsorBlockEnv(this).block(this)
    }

    @Test
    fun ac2LookupRequestsOnlyThePrefixPathWithSortedCategoriesAndSkipActionType() = envTest {
        service.segments(video)
        val request = requests.single()
        assertEquals(HttpMethod.Get, request.method)
        assertEquals("https", request.url.protocol.name)
        assertEquals("sponsor.ajay.app", request.url.host)
        assertEquals("/api/skipSegments/${VideoIdHash.prefix(video)}", request.url.encodedPath)
        assertEquals(setOf("categories", "actionTypes"), request.url.parameters.names())
        assertEquals(
            """["interaction","intro","outro","preview","selfpromo","sponsor"]""",
            request.url.parameters["categories"],
        )
        assertEquals("""["skip"]""", request.url.parameters["actionTypes"])
        assertEquals("", request.bodyText())
    }

    @Test
    fun ac6DisabledMakesNoRequestAndNeverCreatesTheClient() = envTest { scope ->
        settings.set(AppSettings.SponsorBlockEnabled, false)
        settings.set(AppSettings.SponsorBlockSendViews, true)
        assertEquals(emptyList(), service.segments(video))
        service.reportSkipped(video, Segment(0.seconds, 60.seconds, SegmentCategory.Sponsor))
        scope.runCurrent()
        assertTrue(requests.isEmpty())
        assertEquals(0, clientsCreated)
    }

    @Test
    fun ac10FixtureReturnsOnlyTheTargetVideosSegments() = envTest {
        categories.setAction(SegmentCategory.MusicOfftopic, SegmentAction.Skip)
        categories.setAction(SegmentCategory.Filler, SegmentAction.Skip)
        val segments = service.segments(video)
        assertEquals(
            listOf(
                Segment(0.seconds, 51.97.seconds, SegmentCategory.Preview),
                Segment(51.97.seconds, 58.394.seconds, SegmentCategory.Intro),
                Segment(56.208.seconds, 134.034.seconds, SegmentCategory.Sponsor),
                Segment(681.274.seconds, 687.665.seconds, SegmentCategory.Interaction),
                Segment(687.665.seconds, 697.601.seconds, SegmentCategory.Outro),
            ),
            segments,
        )
        // The neighbour is in the same bucket but has no skip segments: nothing of other videos leaks into the result.
        assertEquals(emptyList(), service.segments(neighbour))
        assertEquals(1, requests.size)
    }

    @Test
    fun ac11InvalidSegmentsAreDroppedAndOtherVideosEntriesIgnored() = envTest {
        handler = { respondJson(synthetic("sponsorblock-edge.synthetic.json")) }
        assertEquals(
            listOf(
                Segment(10.seconds, 20.seconds, SegmentCategory.Sponsor),
                Segment(50.seconds, 60.seconds, SegmentCategory.SelfPromo),
                Segment(70.seconds, 80.seconds, SegmentCategory.Interaction),
            ),
            service.segments(SponsorBlockEnv.synthetic),
        )
    }

    @Test
    fun ac11NotFoundIsAnEmptyResult() = envTest {
        handler = { respondError(HttpStatusCode.NotFound) }
        assertEquals(emptyList(), service.segments(video))
    }

    @Test
    fun ac11ServerErrorTimeoutMalformedJsonAndOversizeBodiesThrow() = envTest {
        handler = { respondError(HttpStatusCode.ServiceUnavailable) }
        assertFailsWith<SponsorBlockStatusException> { service.segments(video) }

        handler = { awaitCancellation() }
        assertFailsWith<Exception> { service.segments(video) }

        handler = { respondJson("""[{"videoID": """) }
        assertFailsWith<Exception> { service.segments(video) }
        handler = { respondJson("""{"videoID": "x"}""") }
        assertFailsWith<SegmentsFormatException> { service.segments(video) }

        val oversize = ByteArray(2 * 1024 * 1024 + 1) { ' '.code.toByte() }
        handler = { respond(oversize) }
        assertFailsWith<ResponseTooLargeException> { service.segments(video) }
        handler = { respond(ByteReadChannel(oversize)) }
        assertFailsWith<ResponseTooLargeException> { service.segments(video) }

        // Nothing failed was cached: the fixture is served on the next call.
        handler = { respondJson(ThirdPartyFixtures.sponsorBlockBucket()) }
        assertEquals(5, service.segments(video).size)
    }

    @Test
    fun ac11TimeoutIsTenSeconds() = envTest { scope ->
        handler = { awaitCancellation() }
        val start = scope.testScheduler.currentTime
        assertFailsWith<Exception> { service.segments(video) }
        assertEquals(10.seconds.inWholeMilliseconds, scope.testScheduler.currentTime - start)
    }

    @Test
    fun ac12OnlyCategoriesThatAreNotOffAreRequested() = envTest {
        SegmentCategory.entries.forEach { categories.setAction(it, SegmentAction.Off) }
        categories.setAction(SegmentCategory.Outro, SegmentAction.Show)
        categories.setAction(SegmentCategory.Filler, SegmentAction.Ask)
        val segments = service.segments(video)
        assertEquals("""["filler","outro"]""", requests.single().url.parameters["categories"])
        assertEquals(listOf(SegmentCategory.Outro), segments.map { it.category })
    }

    @Test
    fun ac12AllCategoriesOffMakesNoRequest() = envTest {
        SegmentCategory.entries.forEach { categories.setAction(it, SegmentAction.Off) }
        assertEquals(emptyList(), service.segments(video))
        assertTrue(requests.isEmpty())
        assertEquals(0, clientsCreated)
    }

    @Test
    fun ac13CacheServesTheBucketForAnHourAndPerCategorySet() = envTest {
        service.segments(video)
        service.segments(video)
        service.segments(neighbour)
        assertEquals(1, lookups.size)
        clock.advanceBy(59.minutes)
        service.segments(video)
        assertEquals(1, lookups.size)
        clock.advanceBy(1.minutes)
        service.segments(video)
        assertEquals(2, lookups.size)
        categories.setAction(SegmentCategory.Filler, SegmentAction.Skip)
        service.segments(video)
        assertEquals(3, lookups.size)
        assertEquals(1, clientsCreated)
    }

    @Test
    fun ac13ErrorsAreNotCached() = envTest {
        handler = { respondError(HttpStatusCode.InternalServerError) }
        assertFailsWith<SponsorBlockStatusException> { service.segments(video) }
        handler = { respondJson(ThirdPartyFixtures.sponsorBlockBucket()) }
        assertEquals(5, service.segments(video).size)
        assertEquals(2, lookups.size)
    }

    @Test
    fun ac13ConcurrentCallsShareOneRequest() = envTest { scope ->
        val gate = CompletableDeferred<Unit>()
        handler = {
            gate.await()
            respondJson(ThirdPartyFixtures.sponsorBlockBucket())
        }
        val first = scope.async { service.segments(video) }
        val second = scope.async { service.segments(neighbour) }
        val third = scope.async { service.segments(video) }
        scope.runCurrent()
        assertEquals(1, requests.size)
        gate.complete(Unit)
        assertEquals(5, first.await().size)
        assertEquals(emptyList(), second.await())
        assertEquals(first.await(), third.await())
        assertEquals(1, requests.size)
    }

    @Test
    fun ac13DisablingSponsorBlockClearsTheCache() = envTest { scope ->
        service.segments(video)
        settings.set(AppSettings.SponsorBlockEnabled, false)
        scope.runCurrent()
        settings.set(AppSettings.SponsorBlockEnabled, true)
        scope.runCurrent()
        service.segments(video)
        assertEquals(2, lookups.size)
    }

    @Test
    fun ac14TooManyRequestsSuspendsForRetryAfterSeconds() = envTest {
        handler = { respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "30")) }
        assertEquals(emptyList(), service.segments(video))
        handler = { respondJson(ThirdPartyFixtures.sponsorBlockBucket()) }
        clock.advanceBy(29.seconds)
        assertEquals(emptyList(), service.segments(video))
        assertEquals(1, requests.size)
        clock.advanceBy(1.seconds)
        assertEquals(5, service.segments(video).size)
        assertEquals(2, requests.size)
    }

    @Test
    fun ac14TooManyRequestsWithoutRetryAfterSuspendsForSixtySecondsAndLongValuesAreCapped() = envTest {
        handler = { respondError(HttpStatusCode.TooManyRequests) }
        service.segments(video)
        clock.advanceBy(59.seconds)
        service.segments(video)
        assertEquals(1, requests.size)
        clock.advanceBy(1.seconds)
        handler = { respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "86400")) }
        service.segments(video)
        assertEquals(2, requests.size)
        clock.advanceBy(10.minutes)
        handler = { respondJson(ThirdPartyFixtures.sponsorBlockBucket()) }
        assertEquals(5, service.segments(video).size)
        assertEquals(3, requests.size)
        assertFalse(lookups.any { it.url.parameters.names().size != 2 })
    }
}
