package tv.telvy.data.youtube.newpipe

import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
import kotlin.time.Instant

/**
 * Replays recorded HTTP exchanges (in order) for NewPipe; fails the test on any unexpected request.
 *
 * [resourceDir] is a scenario directory (`…/fixtures/<scenario>`). Each request is matched with the first unused
 * exchange of the same [FixtureRequestKey] (method, URL without volatile query parameters, normalised body hash); once
 * all of them are used, the last one is replayed again (tests sharing a scenario record each distinct exchange once).
 * A request matching no exchange throws an [AssertionError] (which NewPipe does not catch) and is listed in
 * [unexpectedRequests].
 */
internal class FixtureDownloader(resourceDir: String) : Downloader() {
    private val dir = File(resourceDir)
    private val exchanges: List<Exchange> = FixtureFormat.exchangeFiles(dir).map(FixtureFormat::read).also {
        check(it.isNotEmpty()) { "No fixtures in $resourceDir; record them with recordFixtures" }
    }
    private val used = BooleanArray(exchanges.size)

    /**
     * When the scenario was recorded: the earliest response `Date` header. Replay pins the source's clock here, so
     * time-dependent decisions (cache staleness against the recorded URLs' `expire`) are the same as when recording.
     */
    val recordedAt: Instant = exchanges.asSequence()
        .flatMap { exchange -> exchange.headers.filterKeys { it.equals("date", ignoreCase = true) }.values.flatten() }
        .map { Instant.fromEpochMilliseconds(ZonedDateTime.parse(it, RFC_1123_DATE_TIME).toInstant().toEpochMilli()) }
        .minOrNull()
        ?: error("No response Date header in $resourceDir fixtures")
    private val unexpected = mutableListOf<String>()
    private val served = mutableListOf<String>()

    /** `METHOD url` of requests that matched no recorded exchange. */
    val unexpectedRequests: List<String> @Synchronized get() = unexpected.toList()

    /** `METHOD url` of every request served, in order. */
    val servedRequests: List<String> @Synchronized get() = served.toList()

    @Synchronized
    override fun execute(request: Request): Response {
        val url = FixtureRequestKey.url(request.url())
        val bodyHash = FixtureRequestKey.bodyHash(request.dataToSend())
        val matching = exchanges.indices.filter {
            FixtureRequestKey.matches(exchanges[it], request.httpMethod(), url, bodyHash)
        }
        val index = matching.firstOrNull { !used[it] } ?: matching.lastOrNull()
        if (index == null) {
            unexpected += "${request.httpMethod()} $url"
            throw AssertionError("Unexpected request ${request.httpMethod()} $url (not in ${dir.name} fixtures)")
        }
        used[index] = true
        served += "${request.httpMethod()} $url"
        val exchange = exchanges[index]
        return Response(exchange.status, exchange.message, exchange.headers, exchange.body, exchange.latestUrl)
    }
}

/**
 * Developer-only: forwards to a real [delegate] and writes every exchange, scrubbed with [FixtureScrubber], to
 * [scenarioDir] in the [FixtureDownloader] format. Requests an earlier test of the same scenario already recorded are
 * answered from that recording (as on replay), so every test sees consistent responses. Used by `recordFixtures`,
 * never by `check`.
 */
internal class FixtureRecorder(private val delegate: Downloader, private val scenarioDir: File) : Downloader() {
    private val existing = FixtureFormat.exchangeFiles(scenarioDir).map(FixtureFormat::read)
    private val replay = if (existing.isEmpty()) null else FixtureDownloader(scenarioDir.path)
    private var index = existing.size

    /** Hosts of all recorded requests (checked against the downloader's allow-list). */
    private val recordedHosts = sortedSetOf<String>()
    val hosts: Set<String> @Synchronized get() = recordedHosts.toSet()

    @Synchronized
    override fun execute(request: Request): Response {
        val keyUrl = FixtureRequestKey.url(request.url())
        val bodyHash = FixtureRequestKey.bodyHash(request.dataToSend())
        if (existing.any { FixtureRequestKey.matches(it, request.httpMethod(), keyUrl, bodyHash) }) {
            return replay!!.execute(request)
        }
        val url = FixtureScrubber.scrubText(request.url())
        val response = delegate.execute(request)
        recordedHosts += java.net.URI(request.url()).host
        val exchange = Exchange(
            method = request.httpMethod(),
            url = url,
            requestBodySha256 = bodyHash,
            status = response.responseCode(),
            message = response.responseMessage().orEmpty(),
            headers = FixtureScrubber.scrubHeaders(response.responseHeaders()),
            body = FixtureScrubber.scrubText(response.responseBody()),
            latestUrl = FixtureScrubber.scrubText(response.latestUrl()),
        )
        FixtureFormat.write(scenarioDir, index++, exchange)
        return response
    }
}
