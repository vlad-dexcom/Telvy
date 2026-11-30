@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.youtube.innertube

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.network.CleartextRequestException
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.Rating
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class ErrorsTest {
    private fun unavailable(error: AppError): UnavailableReason = assertIs<AppError.Unavailable>(error).reason

    @Test
    fun ac26StatusAndBodyErrorsMapPerTheTable() = envTest {
        signIn("a")
        val youtube = youtube()
        var reply: Reply = Reply.Status(429)
        script = { if (it.isInnerTube) reply else null }
        assertEquals(UnavailableReason.BotCheck, unavailable(youtube.history().failure()))
        reply = Reply.Json(200, """{"error":{"code":400,"message":"Sign in to confirm you're not a bot"}}""")
        assertEquals(UnavailableReason.BotCheck, unavailable(youtube.history().failure()))
        reply = Reply.Status(404)
        assertEquals(
            UnavailableReason.NotFound,
            unavailable(youtube.playlistEntries(Synthetic.privatePlaylist).failure())
        )
        reply = Reply.Json(200, """{"alerts":[{"alertRenderer":{"type":"ERROR","text":{"simpleText":"Gone"}}}]}""")
        assertEquals(
            UnavailableReason.NotFound,
            unavailable(youtube.playlistEntries(Synthetic.privatePlaylist).failure())
        )
        reply = Reply.Json(200, """{"contents":{"singleColumnWatchNextResults":{}}}""")
        assertEquals(UnavailableReason.NotFound, unavailable(youtube.videoState(Synthetic.video(1)).failure()))
        reply = Reply.Status(403)
        assertEquals(
            UnavailableReason.Private,
            unavailable(youtube.playlistEntries(Synthetic.privatePlaylist).failure())
        )
        assertEquals(UnavailableReason.Private, unavailable(youtube.videoState(Synthetic.video(1)).failure()))
        assertEquals(403, assertIs<AppError.Http>(youtube.history().failure()).status)
        reply = Reply.Status(400)
        assertEquals(400, assertIs<AppError.Http>(youtube.subscribe(Synthetic.channel1).failure()).status)
        reply = Reply.Status(401)
        val reauth = assertIs<AppError.AuthRequired>(youtube.myPlaylists().failure())
        assertEquals(AuthRequiredReason.ReauthRequired, reauth.reason)
        reply = Reply.Json(200, "{not json")
        assertIs<AppError.Parsing>(youtube.history().failure())
        reply = Reply.Json(200, """{"error":{"code":500,"message":"Internal"}}""")
        assertIs<AppError.Parsing>(youtube.history().failure())
        reply = Reply.Io
        assertIs<AppError.Network>(youtube.history().failure())
    }

    @Test
    fun ac26ExceptionsMapToTypedErrorsWithoutDetails() {
        val url = "http://www.youtube.com/youtubei/v1/browse?continuation=secret"
        assertIs<AppError.Security>(mapThrowable("browse", CleartextRequestException(url)))
        assertIs<AppError.Security>(mapThrowable("player", UnsafeServerUrlException()))
        assertIs<AppError.Parsing>(mapThrowable("browse", ResponseTooLargeException()))
        assertIs<AppError.Parsing>(mapThrowable("browse", MalformedResponseException()))
        assertIs<AppError.Network>(mapThrowable("browse", kotlinx.io.IOException(url)))
        val unknown = assertIs<AppError.Unknown>(mapThrowable("browse", IllegalStateException(url)))
        assertFalse("secret" in unknown.message || "http" in unknown.message)
        assertFailsWith<CancellationException> { mapThrowable("browse", CancellationException("stop")) }
    }

    @Test
    fun ac26NoMethodThrowsAndMessagesCarryNoContent() = envTest {
        signIn("a")
        val youtube = youtube()
        val replies = listOf(Reply.Io, Reply.Status(500), Reply.Json(200, "[]"), Reply.Json(200, "{bad"))
        val messages = mutableListOf<String>()
        replies.forEach { reply ->
            script = { if (it.isInnerTube) reply else null }
            everyMethod(youtube).forEach { messages += assertIs<AppResult.Failure>(it, "$reply").error.message }
        }
        messages.forEach { message ->
            listOf("http", "?", "synthVid", "UCx1", "Synthetic", "{").forEach { assertFalse(it in message, message) }
        }
    }

    private suspend fun everyMethod(youtube: AuthenticatedYouTube): List<AppResult<*>> = listOf(
        youtube.subscriptionsFeed(),
        youtube.recommendations(),
        youtube.history(),
        youtube.subscribedChannels(),
        youtube.myPlaylists(),
        youtube.playlistEntries(Synthetic.privatePlaylist),
        youtube.saveTargets(Synthetic.video(1)),
        youtube.addToPlaylist(Synthetic.publicPlaylist, Synthetic.video(1)),
        youtube.videoState(Synthetic.video(1)),
        youtube.setRating(Synthetic.video(1), Rating.Like),
        youtube.subscribe(Synthetic.channel1),
        youtube.startWatchSession(Synthetic.video(1)),
    )

    @Test
    fun ac27OversizedBodiesAreAbortedAsParsing() = envTest {
        signIn("a")
        val youtube = youtube(InnerTubeEnv.Config.copy(maxResponseBytes = 64 * 1024))
        script = { if (it.isInnerTube) Reply.Large(64L * 1024 + 1) else null }
        assertIs<AppError.Parsing>(youtube.history().failure())
        script = { if (it.isInnerTube) Reply.Large(64L * 1024) else null }
        // Exactly at the limit is read (and then fails only because it is not JSON).
        assertEquals("browse: malformed response", youtube.history().failure().message)
    }

    @Test
    fun ac28CancellationReachesTheEngineAndPropagates() = envTest {
        signIn("a")
        val youtube = youtube()
        script = { if (it.isInnerTube) Reply.Hang else null }
        val call = scope.async { youtube.history() }
        scope.runCurrent()
        assertEquals(1, innerTube.size)
        val cancelledAt = scope.testScheduler.currentTime
        call.cancel()
        scope.advanceTimeBy(1.seconds)
        scope.runCurrent()
        val engineCancelled = hangCancelledAtMs
        assertTrue(engineCancelled != null && engineCancelled - cancelledAt <= 1_000, "engine request not cancelled")
        assertFailsWith<CancellationException> { call.await() }
    }

    @Test
    fun ac28AllWorkRunsOnTheIoDispatcher() = envTest {
        signIn("a")
        load("history")
        val io = CountingDispatcher(dispatcher)
        val provider = object : DispatcherProvider {
            override val main: CoroutineDispatcher get() = error("main used")
            override val io: CoroutineDispatcher get() = io
            override val default: CoroutineDispatcher get() = error("default used")
        }
        val youtube = InnerTubeFactory.create(
            engine,
            networkConfig,
            InnerTubeEnv.Config,
            repository,
            repository,
            provider,
            clock
        )
        youtube.history().success()
        assertTrue(io.dispatches > 0)
    }

    @Test
    fun ac29LocaleAndClientIdentityInRequestBodies() = envTest {
        signIn("a")
        load("history")
        load("channels")
        val youtube = youtube()
        youtube.history().success()
        youtube.updateLocale("de-DE", "AT")
        youtube.subscribedChannels().success()
        val clients = innerTube.map {
            Json.parseToJsonElement(
                it.body!!
            ).jsonObject["context"]!!.jsonObject["client"]!!.jsonObject
        }
        assertEquals(
            listOf("\"en\"" to "\"US\"", "\"de\"" to "\"AT\""),
            clients.map { it["hl"].toString() to it["gl"].toString() }
        )
        clients.forEach {
            assertEquals("\"${TvClient.NAME}\"", it["clientName"].toString())
            assertEquals("\"${TvClient.VERSION}\"", it["clientVersion"].toString())
        }
        innerTube.forEach {
            assertEquals(TvClient.USER_AGENT, it.headers["User-Agent"])
            assertEquals("false", it.url.parameters["prettyPrint"])
            assertEquals(null, it.url.parameters["key"])
            assertTrue(it.url.toString().startsWith(TvClient.BASE_URL))
        }
    }

    /** Bug fix: the app language in the system country ("ru-US") is not a YouTube hl and got HTTP 400 for every call. */
    @Test
    fun ac29HlIsAlwaysAYouTubeLanguage() = envTest {
        signIn("a")
        load("history")
        val youtube = youtube()
        youtube.updateLocale("ru-US", "US")
        youtube.history().success()
        val client = Json.parseToJsonElement(innerTube.single().body!!).jsonObject["context"]!!
            .jsonObject["client"]!!.jsonObject
        assertEquals("\"ru\"", client["hl"].toString())
        assertEquals("\"US\"", client["gl"].toString())
    }

    @Test
    fun youTubeHlMapsTagsToTheYouTubeLanguageList() {
        mapOf(
            "ru-US" to "ru", "en-LT" to "en", "de-AT" to "de", "ru" to "ru", "en-US" to "en", "en-GB" to "en-GB",
            "pt-BR" to "pt-BR", "pt_PT" to "pt-PT", "es-419" to "es-419", "es-MX" to "es", "zh" to "zh-CN",
            "zh-Hant-TW" to "zh-TW", "zh-HK" to "zh-HK", "sr-Latn-RS" to "sr-Latn", "he-IL" to "iw", "nb-NO" to "no",
            "en-US-u-rg-ltzzzz" to "en", "und" to "en", "" to "en", "12-34" to "en",
        ).forEach { (tag, hl) -> assertEquals(hl, youTubeHl(tag), tag) }
    }

    @Test
    fun ac29NoPublicKnobForClientIdentityOrHosts() {
        val configFields = InnerTubeConfig::class.java.declaredFields.map { it.name }.filterNot {
            it.contains(
                '$'
            )
        }.toSet()
        assertEquals(setOf("languageTag", "country", "maxResponseBytes", "watchtimeInterval"), configFields)
        val api = AuthenticatedYouTube::class.java.methods.map { it.name.substringBefore('-') }.toSet()
        val extra = InnerTubeAuthenticatedYouTube::class.java.methods
            .filter { it.declaringClass == InnerTubeAuthenticatedYouTube::class.java && !it.isSynthetic }
            .map { it.name.substringBefore('-') }
            .filterNot { it in api || it == "toString" }
            .toSet()
        assertEquals(setOf("updateLocale"), extra)
        val factoryParameters = InnerTubeFactory::class.java.methods.filter { it.name.startsWith("create") }
            .flatMap { it.parameterTypes.toList() }.map { it.simpleName }.toSet()
        assertTrue(factoryParameters.none { it == "String" }, "$factoryParameters")
    }

    private class CountingDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
        var dispatches = 0

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatches++
            delegate.dispatch(context, block)
        }
    }
}
