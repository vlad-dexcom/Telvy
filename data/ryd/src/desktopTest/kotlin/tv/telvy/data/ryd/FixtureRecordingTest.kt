// Developer-only tasks against the real service; no DispatcherProvider to inject here.
@file:Suppress("InjectDispatcher")

package tv.telvy.data.ryd

import io.ktor.client.request.parameter
import io.ktor.client.request.url
import io.ktor.http.HttpMethod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.NetworkConfig
import tv.telvy.data.thirdparty.testing.ThirdPartyFixtures
import java.io.File
import kotlin.test.Test

/**
 * `./gradlew :data:ryd:recordFixtures` (never part of `check`): re-records `/votes` of TELVY_FIXTURE_VIDEO (default
 * `ThirdPartyFixtures.videoId`). Only the body is stored. After recording, update the assertions of `RydFixtureTest`.
 */
class FixtureRecordingTest {
    @Test
    fun recordVotes() {
        Assume.assumeTrue("recordFixtures only", System.getProperty("telvy.recordFixtures") == "true")
        val dir = File(checkNotNull(System.getProperty("telvy.fixtureDir")))
        val video = System.getenv("TELVY_FIXTURE_VIDEO")?.let(::VideoId) ?: ThirdPartyFixtures.videoId
        runBlocking(Dispatchers.IO) {
            createRydHttpClient(NetworkConfig(userAgent = "Telvy/fixtures")).use { client ->
                val reply = client.exchange(maxBytes = 16L * 1024) {
                    method = HttpMethod.Get
                    url("https://$RYD_HOST/votes")
                    parameter("videoId", video.value)
                }
                check(reply.status == 200) { "HTTP ${reply.status}" }
                File(dir, "ryd-votes.json").writeText(checkNotNull(reply.body))
            }
        }
    }
}
