package tv.telvy.data.youtube.innertube

import tv.telvy.core.network.HttpLogLevel
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.Rating
import java.io.File
import java.net.URLDecoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class PrivacyTest {
    /** Values of continuation, page-token and feedback-token keys (`"key": "value"`, any spacing). */
    private val secretValue = Regex(""""(?:continuation|token|feedbackToken)"\s*:\s*"([^"]+)"""")

    private val fixtureFiles = FixtureFormat.root.walkTopDown().filter {
        it.isFile && it.name.endsWith(".json.gz")
    }.toList()

    /** Continuation strings, feedback tokens, titles and channel names of every fixture. */
    private fun fixtureSecrets(): Set<String> {
        val bodies = fixtureFiles.map { FixtureFormat.read(it).body }
        val continuations = bodies.flatMap { body ->
            secretValue.findAll(body).map { it.groupValues[1] }.toList()
        }
        val title = Regex("Synthetic [A-Za-z]+ [A-Za-z]+")
        check(continuations.any { it.startsWith("synthFeedback") }) { "feedback tokens not scanned" }
        val titles = bodies.flatMap { body -> title.findAll(body).map { it.value }.toList() }
        return (continuations + titles).toSet()
    }

    @Test
    fun ac30LogsAtVerboseWithHeaderLoggingContainNoSecretsOrContent() = envTest(HttpLogLevel.Headers) {
        signIn("a")
        load("recommendations")
        load("subscriptions")
        load("history", "history-remove", "playlists", "playlist-private", "save-targets", "video-state", "actions")
        load("player")
        val youtube = youtube()
        exerciseEverything(youtube)
        // Failures and refreshes are logged too.
        script = { if (it.isInnerTube) Reply.Status(401) else null }
        youtube.history()
        statsReply = { Reply.Status(500) }

        assertTrue(logs.entries.any { it.tag == "HTTP" }, "header logging was not active")
        assertTrue(logs.entries.any { it.tag == TAG }, "module logging was not active")
        val logged = logs.entries.joinToString("\n") { it.message + " " + it.throwable?.message.orEmpty() }
        val cpns = stats.mapNotNull { it.query["cpn"] }
        assertTrue(cpns.isNotEmpty())
        val forbidden = issued.values.flatten() + listOf("1//synthetic-refresh-a", InnerTubeEnv.DEVICE_CODE) + cpns +
            fixtureSecrets() + listOf(
                "cl=700000000", "docid=", "/api/stats/", "responseContext", "tvBrowseRenderer", "tileRenderer\":",
                "Synthetic Channel", "Synthetic video", "synthVid", "UCx1Synthetic",
            )
        forbidden.forEach { assertFalse(it in logged, "log contains $it") }
    }

    @Test
    fun ac8HomeFeedLogsContainNoTitlesChipsTokensOrIds() = envTest(HttpLogLevel.Headers) {
        signIn("a")
        load("home-2025", "home-chips", "home-nav", "home-topics")
        val youtube = youtube()
        var page = youtube.homeFeed().success()
        while (page.next != null) page = youtube.homeFeedPage(page.next!!).success()
        val chips = youtube.homeFeed().success().chips
        chips.take(2).forEach { youtube.homeFeedPage(it.page).success() }
        youtube.homeFeed().success()
        val music = youtube.homeFeed(HomeTopic.Music).success()
        youtube.homeFeedPage(music.next!!).success()
        listOf(HomeTopic.Gaming, HomeTopic.News, HomeTopic.Sports).forEach { youtube.homeFeed(it).success() }
        script = { if (it.isInnerTube) Reply.Status(401) else null }
        youtube.homeFeed()

        assertTrue(logs.entries.any { it.tag == "HTTP" }, "header logging was not active")
        val logged = logs.entries.joinToString("\n") { it.message + " " + it.throwable?.message.orEmpty() }
        val homeSecrets = fixtureSecrets().filter { "Home" in it || "Chip" in it || "home" in it || "chip" in it }
        assertTrue(homeSecrets.size > 10, "home fixtures not scanned")
        val forbidden = issued.values.flatten() + fixtureSecrets() + listOf(
            "Synthetic", "synthVid", "UCx1Synthetic", "4qmFsg", "FEtopics", "avatarLockup", "chipCloud",
        )
        forbidden.forEach { assertFalse(it in logged, "log contains $it") }
    }

    @Test
    fun ac9HomeFixturesAreSyntheticAndCoveredByTheScan() {
        // continue-watching AC-6: the history-removal fixtures too.
        val home = listOf("home-2025", "home-chips", "home-nav", "home-topics", "home-2026", "home-unknown-tiles") +
            listOf("history", "history-continuation", "history-remove") +
            listOf("history-remove-unprocessed", "history-remove-error")
        val generator = File("tools/generate_synthetic_fixtures.py").readText()
        home.forEach { scenario ->
            assertTrue("S[\"$scenario\"]" in generator, "$scenario is not generated")
            val files = File(FixtureFormat.root, scenario).listFiles().orEmpty().filter { it.name.endsWith(".json.gz") }
            assertTrue(files.isNotEmpty(), scenario)
            assertTrue(fixtureFiles.containsAll(files), "$scenario not covered by the AC-31 scan")
            // Synthetic exchanges have no recorded request digest; a capture would have one.
            files.forEach { assertEquals(null, FixtureFormat.read(it).requestBodySha256, it.path) }
        }
    }

    private suspend fun InnerTubeEnv.exerciseEverything(youtube: AuthenticatedYouTube) {
        val recommendations = youtube.recommendations().success()
        youtube.sectionItems(recommendations.items.first().next!!).success()
        var page = youtube.subscriptionsFeed().success()
        while (page.next != null) page = youtube.subscriptionsFeed(page.next).success()
        val removable = youtube.history().success().items.first { it.removal != null }
        youtube.removeFromHistory((removable.item as ContentItem.VideoItem).video.id, removable.removal!!).success()
        youtube.myPlaylists().success()
        val entries = youtube.playlistEntries(Synthetic.privatePlaylist).success()
        youtube.playlistEntries(Synthetic.privatePlaylist, entries.next).success()
        youtube.saveTargets(Synthetic.video(1)).success()
        repeat(3) { youtube.videoState(Synthetic.video(it + 1)).success() }
        youtube.setRating(Synthetic.video(1), Rating.Like).success()
        youtube.setRating(Synthetic.video(1), Rating.Dislike).success()
        youtube.setRating(Synthetic.video(1), Rating.None).success()
        youtube.subscribe(Synthetic.channel2).success()
        youtube.unsubscribe(Synthetic.channel2).success()
        youtube.addToPlaylist(Synthetic.publicPlaylist, Synthetic.video(1)).success()
        youtube.removeFromPlaylist(Synthetic.publicPlaylist, Synthetic.video(1))
        val session = youtube.startWatchSession(Synthetic.video(1)).success()
        session.onProgress(0.seconds, isPlaying = true).success()
        statsReply = { Reply.Status(500) }
        session.onProgress(1.seconds, isPlaying = false)
        statsReply = { Reply.Status(204) }
        session.finish(2.seconds).success()
    }

    @Test
    fun ac30PingsOnEitherAllowedHostAreNeverHttpLogged() = envTest(HttpLogLevel.Headers) {
        signIn("a")
        val youtube = youtube()
        listOf(
            "https://www.youtube.com/api/stats/watchtime?docid=x",
            "https://S.youtube.com/api/stats/watchtime?docid=x"
        )
            .forEach { url ->
                val player = """{"playbackTracking":{"videostatsPlaybackUrl":{"baseUrl":"$url"},""" +
                    """"videostatsWatchtimeUrl":{"baseUrl":"$url"}}}"""
                script = { if (it.endpoint == "player") Reply.Json(200, player) else Reply.Status(204) }
                youtube.startWatchSession(
                    Synthetic.video(1)
                ).success().onProgress(0.seconds, isPlaying = true).success()
            }
        val cpns = sent.mapNotNull { it.query["cpn"] }
        assertEquals(2, cpns.size)
        val logged = logs.entries.joinToString("\n") { it.message }
        assertTrue("/youtubei/v1/player" in logged, "header logging was not active")
        (cpns + "/api/stats/").forEach { assertFalse(it in logged, "log contains $it") }
    }

    @Test
    fun ac31FixturesContainNoCredentialsSessionIdsOrPersonalData() {
        assertTrue(fixtureFiles.size >= 20, "fixtures missing")
        val placeholder = FixtureScrubber.PLACEHOLDER
        val privateTerms = System.getenv("TELVY_FIXTURE_PRIVATE_TERMS")?.split(',')?.map { it.trim() }
            ?.filter { it.isNotEmpty() }.orEmpty()
        val violations = fixtureFiles.flatMap { file ->
            val raw = FixtureFormat.gunzip(file)
            val body = FixtureFormat.read(file).body
            val unescaped = body.replace("\\\"", "\"").replace("\\u0026", "&").replace("\\u003d", "=")
            val decoded = runCatching { URLDecoder.decode(unescaped, Charsets.UTF_8) }.getOrDefault(unescaped)
            val forms = listOf(raw, body, unescaped, decoded)
            buildList {
                forms.forEach { text ->
                    Regex("(?i)authorization|set-cookie|\\bcookie\\b|ya29\\.|1//0|Bearer ").findAll(text)
                        .forEach { add("${file.path}: ${it.value}") }
                    Regex(""""(${FixtureScrubber.ScrubbedKeys.joinToString("|")})"\s*:\s*"([^"]*)"""").findAll(text)
                        .filter { it.groupValues[2] != placeholder }
                        .forEach { add("${file.path}: ${it.groupValues[1]}") }
                    Regex(""""key"\s*:\s*"visitor_data"\s*,\s*"value"\s*:\s*"([^"]*)"""").findAll(text)
                        .filter { it.groupValues[1] != placeholder }.forEach { add("${file.path}: visitor_data") }
                    Regex("""[?&](${FixtureScrubber.ScrubbedParams.joinToString("|")})=([^&"\s\\]*)""").findAll(text)
                        .filter { it.groupValues[2] != placeholder }
                        .forEach { add("${file.path}: ${it.groupValues[1]}=") }
                    if (FixtureScrubber.VisitorIdToken.containsMatchIn(text)) add("${file.path}: visitor ID token")
                    FixtureScrubber.Email.findAll(text).forEach { add("${file.path}: e-mail") }
                    privateTerms.filter { it in text }.forEach { add("${file.path}: private term") }
                }
            }
        }
        assertEquals(emptyList(), violations.distinct().take(20))
    }

    @Test
    fun ac31ScrubberRemovesEveryIdentifierForm() {
        val visitor = "CgtURVNUVklTSVRPUiiAgICABg" // synthetic: field 1 = "TESTVISITOR"
        val scrubber =
            FixtureScrubber(listOf("Jane Tester", "UCabcdefghijklmnopqrstuv", "https://yt3.ggpht.com/me=s88"))
        val sample = """{"responseContext":{"visitorData":"$visitor","serviceTrackingParams":[{"params":[""" +
            """{"key":"visitor_data","value":"$visitor"}]}]},"trackingParams":"CAEQ","clickTrackingParams":"CBMQ",""" +
            """"serializedShareEntity":"Eg0x","ei":"AbCd","cpn":"q1w2e3r4t5y6u7i8",""" +
            """"url":"https://s.youtube.com/api/stats/watchtime?cpn=abc&ei=def&plid=ghi&vm=jkl&docid=synthVid001",""" +
            """"escaped":"{\"visitorData\":\"$visitor\"}","owner":"Jane Tester","email":"jane.tester@gmail.com",""" +
            """"byline":"jane.tester@gmail.com","channel":"UCabcdefghijklmnopqrstuv",""" +
            """"avatar":"https://yt3.ggpht.com/me=s88"}"""
        val scrubbed = scrubber.scrub(sample)
        val leaks = listOf("Cgt", "CAEQ", "CBMQ", "Eg0x", "AbCd", "q1w2e3", "abc&", "def&", "ghi&", "jkl&")
        (leaks + listOf("Jane", "gmail", "UCabcdef", "me=s88"))
            .forEach { assertFalse(it in scrubbed, "$it survived: $scrubbed") }
        assertTrue("docid=synthVid001" in scrubbed)
        assertTrue(FixtureScrubber.CHANNEL_PLACEHOLDER in scrubbed)
        assertTrue(Regex("UC[A-Za-z0-9_-]{22}").matches(FixtureScrubber.CHANNEL_PLACEHOLDER))
    }

    @Test
    fun fixturesStayWithinTheSizeBudget() {
        assertTrue(fixtureFiles.sumOf { it.length() } < 5L * 1024 * 1024)
        assertFalse(File(FixtureFormat.root, "explore-tmp").exists())
    }
}
