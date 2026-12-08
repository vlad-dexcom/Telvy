package tv.telvy.data.youtube.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.AudioStream
import tv.telvy.core.model.AudioTrackType
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.VideoCodec
import tv.telvy.core.model.VideoId
import tv.telvy.core.model.VideoStream
import tv.telvy.data.youtube.api.StreamDeobfuscator
import tv.telvy.data.youtube.testing.FakeStreamDeobfuscator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** signed-in-streams PR-S2: `ageGatedPlayback` over the synthetic `age-gated-*` fixtures (§3.2, §3.5). */
@Suppress("TooManyFunctions")
class AgeGatedPlaybackTest {
    private val video = VideoId("synthAge001")
    private val deobfuscator = FakeStreamDeobfuscator(signatureTimestamp = 20_788)

    private fun InnerTubeEnv.fixtureBody(scenario: String): String = fixture(scenario, 0).body

    /** The ok-url response with [change] applied to its JSON. */
    private fun InnerTubeEnv.okWith(change: (MutableMap<String, Any?>) -> Unit): String {
        @Suppress("UNCHECKED_CAST")
        val root = toKotlin(Json.parseToJsonElement(fixtureBody("age-gated-ok-url"))) as MutableMap<String, Any?>
        change(root)
        return toJson(root).toString()
    }

    @Suppress("UNCHECKED_CAST")
    private fun details(root: MutableMap<String, Any?>) = root.getValue("videoDetails") as MutableMap<String, Any?>

    private fun InnerTubeEnv.answerPlayer(body: String) {
        script = { if (it.endpoint == "player") Reply.Json(200, body) else null }
    }

    // ---- AC-2, AC-9: prerequisites and request

    @Test
    fun ac2GuestFailsBeforeAnyRequestOrPlayerCall() = envTest {
        val result = youtube().ageGatedPlayback(video, deobfuscator).failure()
        assertEquals(AppError.AuthRequired(AuthRequiredReason.NotSignedIn, result.message), result)
        assertEquals(emptyList(), sent)
        assertEquals(0, deobfuscator.totalCalls)
    }

    @Test
    fun ac9PlayerFailureSendsNoPlayerRequest() = envTest {
        signIn("a")
        val error = AppError.Unavailable(UnavailableReason.Unsupported, "player js 05692067: no solver")
        deobfuscator.playerResult = AppResult.Failure(error)
        assertEquals(error, youtube().ageGatedPlayback(video, deobfuscator).failure())
        assertEquals(emptyList(), sent)
    }

    @Test
    fun ac9BodyCarriesThePlayersSignatureTimestampAndNoBindingFields() = envTest {
        signIn("a")
        load("age-gated-ok-url")
        youtube().ageGatedPlayback(video, deobfuscator).success()
        val request = sent.single()
        assertEquals("player", request.endpoint)
        assertEquals(TvClient.Player.USER_AGENT, request.headers["User-Agent"])
        val body = Json.parseToJsonElement(request.body.orEmpty()).jsonObject
        assertEquals(video.value, body.getValue("videoId").jsonPrimitive.content)
        assertTrue(body.getValue("contentCheckOk").jsonPrimitive.boolean)
        assertTrue(body.getValue("racyCheckOk").jsonPrimitive.boolean)
        val sts = body.getValue("playbackContext").jsonObject.getValue("contentPlaybackContext").jsonObject
            .getValue("signatureTimestamp").jsonPrimitive.int
        assertEquals(20_788, sts)
        val client = body.getValue("context").jsonObject.getValue("client").jsonObject
        assertEquals(TvClient.Player.VERSION, client.getValue("clientVersion").jsonPrimitive.content)
        listOf("visitorData", "tvAppInfo").forEach { assertFalse(it in client, it) }
        assertFalse("serviceIntegrityDimensions" in body)
        // deobfuscate ran once, on the handle player() returned.
        assertEquals(1, deobfuscator.players.single().calls)
    }

    // ---- AC-8: mapping

    @Test
    @Suppress("LongMethod") // one expected value per mapped field
    fun ac8OkUrlMapsDetailsAndStreams() = envTest {
        val account = signIn("a")
        load("age-gated-ok-url")
        val now = clock.now()
        val result = youtube().ageGatedPlayback(video, deobfuscator).success()
        assertEquals(account, result.accountId)
        val details = result.details
        assertEquals("Synthetic age-gated video", details.video.title)
        assertEquals(ChannelId("UCx1Synthetic0Channel001"), details.video.channel.id)
        assertEquals("Synthetic Channel One", details.video.channel.name)
        assertEquals(5400.seconds, details.video.duration)
        assertEquals(12_345L, details.video.viewCount)
        assertEquals("Synthetic description\nline two", details.description)
        assertEquals(listOf("synthetic", "age"), details.tags)
        assertEquals("https://i.ytimg.com/vi/synthAge001/hqdefault.jpg", details.video.thumbnails.single().url)
        assertNull(details.likeCount)
        assertNull(details.channel)
        assertNull(details.category)
        assertFalse(details.isUpcoming)

        val streams = result.streams
        assertEquals(video, streams.videoId)
        assertEquals(now + 21_540.seconds, streams.expiresAt)
        assertEquals(mapOf("User-Agent" to TvClient.Player.USER_AGENT), streams.requestHeaders)
        assertEquals(5400.seconds, streams.duration)
        assertFalse(streams.isLive)
        assertEquals(emptyList(), streams.subtitles)
        assertNull(streams.storyboard)
        // Muxed itag 18 and the OTF itag 399 aren't mapped; all others are, in response order.
        assertEquals(
            listOf(
                videoStream(137, VideoCodec.H264, 1920, 1080, 30, "video/mp4", 0L..740L, 741L..1500L),
                videoStream(248, VideoCodec.VP9, 1920, 1080, 30, "video/webm", 0L..219L, 220L..900L),
                videoStream(337, VideoCodec.VP9, 3840, 2160, 60, "video/webm", null, null, hdr = true),
                videoStream(136, VideoCodec.H264, 1280, 720, 60, "video/mp4", 0L..739L, 740L..1400L),
            ),
            streams.video,
        )
        assertEquals(
            listOf(
                AudioStream(
                    url = "${url(140)}&xtags=acont%3Doriginal%3Alang%3Den&n=done",
                    codecName = "mp4a.40.2",
                    bitrate = 140_000,
                    language = "en",
                    isDefault = true,
                    mimeType = "audio/mp4",
                    trackId = "en.4",
                    displayName = "English original",
                    itag = 140,
                    initRange = 0L..631L,
                    indexRange = 632L..1200L,
                    contentLength = 14_000_000,
                    trackType = AudioTrackType.Original,
                ),
                AudioStream(
                    url = "${url(251)}&xtags=acont%3Ddubbed%3Alang%3Dde&n=done",
                    codecName = "opus",
                    bitrate = 251_000,
                    language = "de",
                    isDefault = false,
                    mimeType = "audio/webm",
                    trackId = "de.3",
                    displayName = "Deutsch",
                    itag = 251,
                    initRange = 0L..265L,
                    indexRange = 266L..900L,
                    contentLength = 25_100_000,
                    trackType = AudioTrackType.Dubbed,
                ),
            ),
            streams.audio,
        )
    }

    /**
     * A finished live stream (e.g. eEJ0fZ11P9c) keeps `isLiveContent = true` with `isLive` false or absent. It is a
     * VOD like NewPipe's POST_LIVE_STREAM: the player only resumes and records history for a non-live video.
     */
    @Test
    fun ac8FinishedLiveStreamIsNotLive() = envTest {
        signIn("a")
        answerPlayer(okWith { details(it)["isLiveContent"] = JsonPrimitive(true) })
        val result = youtube().ageGatedPlayback(video, deobfuscator).success()
        assertFalse(result.details.video.isLive)
        assertEquals(5400.seconds, result.details.video.duration)
        assertFalse(result.streams.isLive)
    }

    /** The real TV `player` omits title/author/description; they come from one `next` call of the same account. */
    @Test
    fun ac8TvShapeTakesTheMissingDetailsFromNext() = envTest {
        signIn("a")
        load("age-gated-tv-shape")
        val details = youtube().ageGatedPlayback(video, deobfuscator).success().details
        assertEquals(listOf("player", "next"), sent.map { it.endpoint })
        val nextBody = Json.parseToJsonElement(sent[1].body.orEmpty()).jsonObject
        assertEquals(video.value, nextBody["videoId"]?.jsonPrimitive?.content)
        assertEquals("Synthetic age-gated video", details.video.title)
        assertEquals(ChannelId("UCx1Synthetic0Channel001"), details.video.channel.id)
        assertEquals("Synthetic Channel One", details.video.channel.name)
        assertEquals(5400.seconds, details.video.duration)
        assertEquals("", details.description)
    }

    @Test
    fun ac8TvShapeNextFailureOrOtherVideoIsReturned() = envTest {
        signIn("a")
        val youtube = youtube()
        val player = fixture("age-gated-tv-shape", 0).body
        val next = fixture("age-gated-tv-shape", 1).body
        script = { if (it.endpoint == "player") Reply.Json(200, player) else Reply.Status(500) }
        assertEquals(
            AppError.Http(500, "next failed: HTTP 500"),
            youtube.ageGatedPlayback(video, deobfuscator).failure(),
        )
        val otherNext = next.replace("synthAge001", "otherVid001")
        script = { if (it.endpoint == "player") Reply.Json(200, player) else Reply.Json(200, otherNext) }
        assertEquals(
            AppError.Parsing("player: unexpected video details"),
            youtube.ageGatedPlayback(video, deobfuscator).failure(),
        )
        assertEquals(0, deobfuscator.deobfuscated.size)
    }

    @Test
    fun ac6CipherFormatsGetSpNamedSignaturesAndNoPot() = envTest {
        signIn("a")
        load("age-gated-ok-cipher")
        val streams = youtube().ageGatedPlayback(video, deobfuscator).success().streams
        val inputs = deobfuscator.deobfuscated.single()
        assertTrue(inputs.all { it.s != null && it.sp == "sig" && "sig=" !in it.url })
        assertEquals(
            "https://rr1---sn-synthetic.googlevideo.com/videoplayback?expire=1800021600&itag=137&source=youtube" +
                "&n=synthN137&sig=SYNTHS137-done&n=done",
            streams.video.first().url,
        )
        val urls = streams.video.map { it.url } + streams.audio.map { it.url }
        assertEquals(6, urls.size)
        assertTrue(urls.none { "pot=" in it })
    }

    @Test
    fun ac6ForeignHostsAndCleartextAreDropped() = envTest {
        signIn("a")
        load("age-gated-foreign-host")
        val streams = youtube().ageGatedPlayback(video, deobfuscator).success().streams
        assertEquals(emptyList(), streams.video)
        assertEquals(listOf(140), streams.audio.map { it.itag })
        assertEquals(1, deobfuscator.deobfuscated.single().size)
        assertTrue(deobfuscator.verified.all { it.startsWith("https://rr1---sn-synthetic.googlevideo.com/") })
    }

    @Test
    fun ac8WrongVideoIdOrMissingTitleIsParsing() = envTest {
        signIn("a")
        val youtube = youtube()
        val parsing = AppError.Parsing("player: unexpected video details")
        answerPlayer(okWith { details(it)["videoId"] = "otherVid001" })
        assertEquals(parsing, youtube.ageGatedPlayback(video, deobfuscator).failure())
        // No title in `player` nor in `next`.
        val untitled = okWith { details(it).remove("title") }
        script = { if (it.endpoint == "player") Reply.Json(200, untitled) else Reply.Json(200, """{"contents":{}}""") }
        assertEquals(parsing, youtube.ageGatedPlayback(video, deobfuscator).failure())
        answerPlayer(okWith { it.remove("videoDetails") })
        assertEquals(parsing, youtube.ageGatedPlayback(video, deobfuscator).failure())
    }

    // ---- AC-10, AC-11, AC-12: status mapping

    @Test
    fun ac10BotCheckRow() = envTest {
        signIn("a")
        load("age-gated-bot-check")
        assertEquals(UnavailableReason.BotCheck, reasonOf(youtube().ageGatedPlayback(video, deobfuscator)))
        assertEquals(0, deobfuscator.deobfuscated.size)
    }

    @Test
    fun ac12NotAgeVerifiedRows() = envTest {
        signIn("a")
        load("age-gated-verify")
        val youtube = youtube()
        assertEquals(
            UnavailableReason.AgeVerificationRequired,
            reasonOf(youtube.ageGatedPlayback(video, deobfuscator)),
        )
        listOf("AGE_CHECK_REQUIRED", "AGE_VERIFICATION_REQUIRED").forEach { status ->
            answerPlayer("""{"playabilityStatus":{"status":"$status"}}""")
            assertEquals(
                UnavailableReason.AgeVerificationRequired,
                reasonOf(youtube.ageGatedPlayback(video, deobfuscator)),
            )
        }
    }

    @Test
    fun ac10UnplayableErrorAndMissingStatusStayAgeRestricted() = envTest {
        signIn("a")
        val youtube = youtube()
        listOf(
            """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"The page needs to be reloaded."}}""",
            """{"playabilityStatus":{"status":"ERROR"}}""",
            """{"videoDetails":{"videoId":"synthAge001","title":"x"}}""",
        ).forEach { body ->
            answerPlayer(body)
            assertEquals(
                UnavailableReason.AgeRestricted,
                reasonOf(youtube.ageGatedPlayback(video, deobfuscator)),
            )
        }
        assertEquals(0, deobfuscator.deobfuscated.size)
    }

    @Test
    fun ac10AuthFailuresMapAsTheLifecycleDoes() = envTest {
        signIn("a")
        script = { if (it.endpoint == "player") Reply.Status(401) else null }
        refreshReply = { Reply.Json(400, """{"error":"invalid_grant"}""") }
        val error = youtube().ageGatedPlayback(video, deobfuscator).failure()
        assertTrue(error is AppError.AuthRequired, error.toString())
    }

    @Test
    fun ac11SabrOnlyIsUnsupportedAndNoUrlReachesStreamInfo() = envTest {
        signIn("a")
        load("age-gated-sabr-only")
        val error = youtube().ageGatedPlayback(video, deobfuscator).failure()
        assertEquals(AppError.Unavailable(UnavailableReason.Unsupported, "player: no direct formats"), error)
        assertEquals(0, deobfuscator.deobfuscated.size)
        assertEquals(0, deobfuscator.verified.size)
    }

    // ---- AC-15 call site

    @Test
    fun ac15VerifiesOneAudioAndTheBestVideoUpTo1080p() = envTest {
        signIn("a")
        load("age-gated-ok-url")
        youtube().ageGatedPlayback(video, deobfuscator).success()
        assertEquals(
            listOf("${url(140)}&xtags=acont%3Doriginal%3Alang%3Den&n=done", "${url(137)}&n=done"),
            deobfuscator.verified,
        )
    }

    @Test
    fun ac15FirstVerifyFailureIsReturned() = envTest {
        signIn("a")
        load("age-gated-ok-url")
        val rejected = AppError.Unavailable(UnavailableReason.Unsupported, "streams rejected: 403")
        deobfuscator.verifyResults["${url(140)}&xtags=acont%3Doriginal%3Alang%3Den&n=done"] =
            AppResult.Failure(rejected)
        assertEquals(rejected, youtube().ageGatedPlayback(video, deobfuscator).failure())
        assertEquals(1, deobfuscator.verified.size)
    }

    // ---- AC-7, AC-3, AC-4

    @Test
    fun ac7AnAccountChangeDuringTheCallDiscardsTheResult() = envTest {
        signIn("b")
        val a = signIn("a")
        load("age-gated-ok-url")
        val switching = object : StreamDeobfuscator by deobfuscator {
            override suspend fun verify(url: String): AppResult<Unit> {
                repository.switchTo(repository.accounts.value.first { it.account.id != a }.account.id)
                return deobfuscator.verify(url)
            }
        }
        val error = youtube().ageGatedPlayback(video, switching).failure()
        assertEquals(AppError.AuthRequired(AuthRequiredReason.NotSignedIn, error.message), error)
    }

    @Test
    fun ac3Ac4NoAuthOnStreamsAndNothingSensitiveLogged() = envTest {
        signIn("a")
        load("age-gated-ok-cipher", "age-gated-ok-url")
        val youtube = youtube()
        val results = listOf(
            youtube.ageGatedPlayback(video, deobfuscator).success(),
            youtube.ageGatedPlayback(video, deobfuscator).success(),
        )
        deobfuscator.deobfuscated.flatten().forEach { assertTrue(AgeGatedParser.isStreamHost(it.url)) }
        results.forEach { result ->
            assertEquals(setOf("User-Agent"), result.streams.requestHeaders.keys)
            assertEquals("AgeGatedPlayback(video=synthAge001, account=[REDACTED])", result.toString())
        }
        deobfuscator.defaultVerifyResult = AppResult.Failure(AppError.Http(503, "streams check"))
        answerPlayer(fixtureBody("age-gated-ok-url"))
        youtube.ageGatedPlayback(video, deobfuscator).failure()
        logs.entries.forEach { entry ->
            listOf("googlevideo", "SYNTHS", "SYNTHSIG", "synthN", "videoDetails", "n=done").forEach {
                assertFalse(it in entry.message, "'$it' logged: ${entry.message}")
            }
        }
    }

    private fun reasonOf(result: AppResult<*>): UnavailableReason? =
        ((result as? AppResult.Failure)?.error as? AppError.Unavailable)?.reason

    @Suppress("LongParameterList")
    private fun videoStream(
        itag: Int,
        codec: VideoCodec,
        width: Int,
        height: Int,
        fps: Int,
        mime: String,
        init: LongRange?,
        index: LongRange?,
        hdr: Boolean = false,
    ) = VideoStream(
        url = "${url(itag)}&n=done",
        codec = codec,
        width = width,
        height = height,
        fps = fps,
        bitrate = 1000L * itag,
        isHdr = hdr,
        mimeType = mime,
        itag = itag,
        initRange = init,
        indexRange = index,
        contentLength = 100_000L * itag,
    )

    private fun url(itag: Int) =
        "https://rr1---sn-synthetic.googlevideo.com/videoplayback?expire=1800021600&itag=$itag&source=youtube" +
            "&n=synthN$itag&sig=SYNTHSIG"

    private fun toKotlin(element: kotlinx.serialization.json.JsonElement): Any? = when (element) {
        is JsonObject -> element.mapValuesTo(LinkedHashMap()) { toKotlin(it.value) }
        is kotlinx.serialization.json.JsonArray -> element.map(::toKotlin).toMutableList()
        is JsonPrimitive -> element
    }

    private fun toJson(value: Any?): kotlinx.serialization.json.JsonElement = when (value) {
        is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k as String to toJson(v) })
        is List<*> -> kotlinx.serialization.json.JsonArray(value.map(::toJson))
        is JsonPrimitive -> value
        is String -> JsonPrimitive(value)
        null -> kotlinx.serialization.json.JsonNull
        else -> error("unexpected $value")
    }
}
