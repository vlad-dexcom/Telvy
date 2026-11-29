// Developer-only tasks against real YouTube; no DispatcherProvider to inject here.
@file:Suppress("InjectDispatcher")

package tv.telvy.data.youtube.innertube

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assume
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import java.io.File
import kotlin.test.Test

/**
 * `./gradlew :data:youtube-innertube:recordFixtures` (never part of `check`): re-records the read-only scenarios with
 * a DEDICATED TEST Google account (spec §3.4, §7 decision 11). Requires TELVY_FIXTURE_VIDEO (a video of the test
 * account's feeds) and TELVY_FIXTURE_PLAYLIST (a private playlist of the account); TELVY_FIXTURE_PRIVATE_TERMS lists
 * the account's channel ID and other identifying strings to scrub, its name and e-mail are added automatically.
 * Mutating scenarios (`actions`, `watch-later`) and edge cases (`player-*`) stay synthetic. After recording, review
 * the diff, run `PrivacyTest`, and update the exact-value assertions of `FeedsTest` to the recorded data.
 */
class FixtureRecordingTest {
    private var scenarioDir: File? = null
    private var index = 0
    private lateinit var scrubber: FixtureScrubber

    @Test
    fun recordReadOnlyScenarios() {
        Assume.assumeTrue("recordFixtures only", System.getProperty("telvy.recordFixtures") == "true")
        val video = VideoId(checkNotNull(System.getenv("TELVY_FIXTURE_VIDEO")) { "TELVY_FIXTURE_VIDEO not set" })
        val playlist = PlaylistId(
            checkNotNull(System.getenv("TELVY_FIXTURE_PLAYLIST")) { "TELVY_FIXTURE_PLAYLIST not set" }
        )
        runBlocking(Dispatchers.IO) {
            val account = LiveAccount.ensureSignedIn()
            val terms = System.getenv("TELVY_FIXTURE_PRIVATE_TERMS").orEmpty().split(',').map { it.trim() } +
                listOfNotNull(account.displayName, account.email) + account.avatar.map { it.url }
            scrubber = FixtureScrubber(terms.filter { it.isNotEmpty() })
            val youtube = recordingYouTube()
            scenario("subscriptions") { pages(3) { youtube.subscriptionsFeed(it) } }
            scenario("recommendations") {
                val first = youtube.recommendations().success()
                first.items.firstNotNullOfOrNull { it.next }?.let { youtube.sectionItems(it).success() }
            }
            scenario("history") { youtube.history().success() }
            scenario("channels") { youtube.subscribedChannels().success() }
            scenario("playlists") { youtube.myPlaylists().success() }
            scenario("playlist-private") { pages(2) { youtube.playlistEntries(playlist, it) } }
            scenario("playlist-wl") { youtube.playlistEntries(PlaylistId("WL")).success() }
            scenario("playlist-ll") { youtube.playlistEntries(PlaylistId("LL")).success() }
            scenario("save-targets") { youtube.saveTargets(video).success() }
            scenario("video-state") { youtube.videoState(video).success() }
            scenario("player") { youtube.startWatchSession(video).success() }
        }
    }

    private suspend fun <T> pages(max: Int, load: suspend (PageToken?) -> tv.telvy.core.common.AppResult<Page<T>>) {
        var next: PageToken? = null
        repeat(max) { page ->
            if (page > 0 && next == null) return
            next = load(next).success().next
        }
    }

    private suspend fun scenario(name: String, block: suspend () -> Unit) {
        val dir = File(FixtureFormat.root, name)
        dir.deleteRecursively()
        scenarioDir = dir
        index = 0
        block()
        scenarioDir = null
        println("Recorded $name: $index exchanges")
    }

    /** The production client stack on a MockEngine that forwards each request to real YouTube and records it. */
    private fun recordingYouTube(): AuthenticatedYouTube {
        val raw = createHttpClient(NetworkConfig(userAgent = TvClient.USER_AGENT, maxRetries = 0))
        val engine = MockEngine { request ->
            if (request.url.host == TvClient.STATS_HOST) return@MockEngine respond("", HttpStatusCode.NoContent)
            val body = (request.body as? TextContent)?.text
            val response = withContext(Dispatchers.IO) {
                raw.request {
                    url(request.url)
                    method = request.method
                    request.headers.forEach { name, values ->
                        if (name != HttpHeaders.UserAgent && name != HttpHeaders.ContentType) {
                            values.forEach { headers.append(name, it) }
                        }
                    }
                    body?.let { setBody(TextContent(it, io.ktor.http.ContentType.Application.Json)) }
                }
            }
            val text = response.bodyAsText()
            val dir = scenarioDir
            if (dir != null && request.url.host == TvClient.API_HOST) {
                val exchange = Exchange(
                    method = request.method.value,
                    url = "https://${request.url.host}${request.url.encodedPath}",
                    endpoint = request.url.encodedPath.removePrefix("/youtubei/v1/"),
                    key = scrubber.scrub(FixtureFormat.requestKey(body)),
                    requestBodySha256 = body?.let { FixtureFormat.sha256(scrubber.scrub(it)) },
                    status = response.status.value,
                    body = scrubber.scrub(text),
                )
                FixtureFormat.write(dir, index++, exchange)
            }
            respond(text, response.status, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        return InnerTubeFactory.create(
            engine,
            LiveAccount.networkConfig,
            InnerTubeConfig("en", "US"),
            LiveAccount.repository,
            LiveAccount.repository,
        )
    }
}
