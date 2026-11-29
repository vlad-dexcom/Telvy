// Developer-only tasks against the real service; no DispatcherProvider to inject here.
@file:Suppress("InjectDispatcher")

package tv.telvy.data.dearrow

import io.ktor.client.request.url
import io.ktor.http.HttpMethod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.NetworkConfig
import tv.telvy.data.thirdparty.api.VideoIdHash
import tv.telvy.data.thirdparty.testing.ThirdPartyFixtures
import java.io.File
import kotlin.test.Test

/**
 * `./gradlew :data:dearrow:recordFixtures` (never part of `check`): re-records the `/api/branding` bucket of
 * TELVY_FIXTURE_VIDEO (default `ThirdPartyFixtures.videoId`). Only the body is stored. After recording, update the
 * exact-value assertions of `DeArrowFixtureTest`.
 */
class FixtureRecordingTest {
    @Test
    fun recordBrandingBucket() {
        Assume.assumeTrue("recordFixtures only", System.getProperty("telvy.recordFixtures") == "true")
        val dir = File(checkNotNull(System.getProperty("telvy.fixtureDir")))
        val video = System.getenv("TELVY_FIXTURE_VIDEO")?.let(::VideoId) ?: ThirdPartyFixtures.videoId
        runBlocking(Dispatchers.IO) {
            createDeArrowHttpClient(NetworkConfig(userAgent = "Telvy/fixtures")).use { client ->
                val reply = client.exchange(maxBytes = 2L * 1024 * 1024) {
                    method = HttpMethod.Get
                    url("https://$DEARROW_HOST/api/branding/${VideoIdHash.prefix(video)}")
                }
                check(reply.status == 200) { "HTTP ${reply.status}" }
                File(dir, "dearrow-branding.json").writeText(checkNotNull(reply.body))
            }
        }
    }
}
