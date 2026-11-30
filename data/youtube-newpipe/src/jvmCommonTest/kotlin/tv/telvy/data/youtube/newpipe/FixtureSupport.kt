package tv.telvy.data.youtube.newpipe

import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import tv.telvy.core.common.DefaultDispatcherProvider
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.core.testing.FakeClock
import tv.telvy.data.youtube.api.PoTokenProvider
import tv.telvy.data.youtube.api.UnavailablePoTokenProvider
import java.io.File
import java.util.Random
import kotlin.time.Clock

/**
 * Fixture-backed sources for tests. Normal runs replay `fixtures/<scenario>` offline with [FixtureDownloader].
 * `./gradlew :data:youtube-newpipe:recordFixtures` sets `telvy.recordFixtures=true`: the same tests then run against
 * real YouTube through [KtorDownloader] and (re)write their scenario with [FixtureRecorder]. `liveSmokeTest` sets
 * `telvy.live=true`: real YouTube, nothing written.
 */
internal object FixtureSupport {
    val fixturesRoot = File("src/jvmCommonTest/resources/fixtures")
    val recording: Boolean get() = System.getProperty("telvy.recordFixtures") == "true"
    val live: Boolean get() = System.getProperty("telvy.live") == "true"

    val defaultConfig = NewPipeConfig(languageTag = "en-US", country = "US")

    /** Recorder hosts of all scenarios recorded in this JVM (checked against the allow-list when recording). */
    val recordedHosts: MutableSet<String> = sortedSetOf()

    class FixtureSource(
        val source: NewPipeYouTubeSource,
        val downloader: Downloader,
        /** Every request NewPipe sent (method, URL, headers, body) in this scenario. */
        val requests: CapturingDownloader,
    ) {
        val unexpectedRequests: List<String>
            get() = (downloader as? FixtureDownloader)?.unexpectedRequests.orEmpty()
    }

    fun source(
        scenario: String,
        config: NewPipeConfig = defaultConfig,
        poTokenProvider: PoTokenProvider = UnavailablePoTokenProvider,
        dispatchers: DispatcherProvider = DefaultDispatcherProvider,
        clock: Clock? = null,
    ): FixtureSource {
        resetNewPipeState()
        val downloader = downloader(scenario, config)
        val capturing = CapturingDownloader(downloader)
        val sourceClock = clock ?: recordingClock(downloader)
        val source = NewPipeYouTubeSourceFactory.install(capturing, config, poTokenProvider, dispatchers, sourceClock)
        return FixtureSource(source, downloader, capturing)
    }

    /**
     * Replay runs at the time the scenario was recorded ([FixtureDownloader.recordedAt]), never at the wall clock:
     * recorded stream URLs carry an `expire` a few hours after recording, and the source's cache compares it with its
     * clock. Recording and live runs use the real clock.
     */
    fun recordingClock(downloader: Downloader): Clock =
        (downloader as? FixtureDownloader)?.let { FakeClock(it.recordedAt) } ?: Clock.System

    fun downloader(scenario: String, config: NewPipeConfig = defaultConfig): Downloader {
        val dir = File(fixturesRoot, scenario)
        return when {
            live -> liveDownloader(config)
            recording && scenario !in frozenScenarios -> {
                // A scenario shared by several tests is cleared once per recording run, then appended to.
                if (clearedScenarios.add(scenario)) dir.deleteRecursively()
                FixtureRecorder(liveDownloader(config), dir).also { recorders += it }
            }
            else -> FixtureDownloader(dir.path)
        }
    }

    private val recorders = mutableListOf<FixtureRecorder>()
    private val clearedScenarios = mutableSetOf<String>()

    /** Recordings that cannot be reproduced at will (an upcoming premiere); `recordFixtures` keeps them. */
    private val frozenScenarios = setOf("video-upcoming")

    fun allRecordedHosts(): Set<String> = recorders.flatMapTo(sortedSetOf()) { it.hosts }

    private fun liveDownloader(config: NewPipeConfig): Downloader = KtorDownloader(
        createHttpClient(NetworkConfig(userAgent = LIVE_USER_AGENT)),
        config.maxResponseBytes,
    )

    /**
     * Makes NewPipe's request sequence deterministic, identical when recording and replaying. (Matching does not rely
     * on it: [FixtureRequestKey] ignores the random `t`/`cpn` nonces.)
     */
    fun resetNewPipeState() {
        YoutubeParsingHelper.resetClientVersion()
        YoutubeParsingHelper.setNumberGenerator(Random(SEED))
        YoutubeJavaScriptPlayerManager.clearAllCaches()
    }

    private const val SEED = 20_261_129L

    // The app's kind of agent: KtorDownloader must replace it (YouTube entity-escapes non-Latin text otherwise).
    private const val LIVE_USER_AGENT = "Telvy/test"
}

/** Records the requests NewPipe sends, then forwards them. */
internal class CapturingDownloader(private val delegate: Downloader) : Downloader() {
    data class Sent(val method: String, val url: String, val headers: Map<String, List<String>>, val body: String?)

    private val sent = mutableListOf<Sent>()

    val all: List<Sent> @Synchronized get() = sent.toList()

    override fun execute(request: Request): Response {
        synchronized(this) {
            sent += Sent(request.httpMethod(), request.url(), request.headers(), request.dataToSend()?.decodeToString())
        }
        return delegate.execute(request)
    }

    fun count(urlPart: String): Int = all.count { urlPart in it.url }
}
