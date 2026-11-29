// Developer-only tasks against the real service; no DispatcherProvider to inject here.
@file:Suppress("InjectDispatcher")

package tv.telvy.data.sponsorblock

import io.ktor.client.request.parameter
import io.ktor.client.request.url
import io.ktor.http.HttpMethod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.NetworkConfig
import tv.telvy.data.thirdparty.api.VideoIdHash
import tv.telvy.data.thirdparty.testing.ThirdPartyFixtures
import java.io.File
import kotlin.test.Test

/**
 * `./gradlew :data:sponsorblock:recordFixtures` (never part of `check`): re-records the `/api/skipSegments` bucket of
 * TELVY_FIXTURE_VIDEO (default `ThirdPartyFixtures.videoId`) for all 8 categories. Only the body is stored. After
 * recording, review the diff and update the exact-value assertions of `SponsorBlockFixtureTest`.
 */
class FixtureRecordingTest {
    @Test
    fun recordSkipSegmentsBucket() {
        Assume.assumeTrue("recordFixtures only", System.getProperty("telvy.recordFixtures") == "true")
        val dir = File(checkNotNull(System.getProperty("telvy.fixtureDir")))
        val video = System.getenv("TELVY_FIXTURE_VIDEO")?.let(::VideoId) ?: ThirdPartyFixtures.videoId
        val categories = SegmentCategory.entries.map { it.apiName }.sorted()
        runBlocking(Dispatchers.IO) {
            createSponsorBlockHttpClient(NetworkConfig(userAgent = "Telvy/fixtures")).use { client ->
                val reply = client.exchange(maxBytes = 2L * 1024 * 1024) {
                    method = HttpMethod.Get
                    url("https://$SPONSORBLOCK_HOST/api/skipSegments/${VideoIdHash.prefix(video)}")
                    parameter("categories", categories.joinToString(",", "[", "]") { "\"$it\"" })
                    parameter("actionTypes", "[\"skip\"]")
                }
                check(reply.status == 200) { "HTTP ${reply.status}" }
                File(dir, "sponsorblock-skipSegments.json").writeText(checkNotNull(reply.body))
            }
        }
    }
}
