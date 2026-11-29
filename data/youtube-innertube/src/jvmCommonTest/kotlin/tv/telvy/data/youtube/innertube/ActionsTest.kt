@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.youtube.innertube

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.model.Account
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.security.Secret
import tv.telvy.data.auth.AccessTokenProvider
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DeviceFlowState
import tv.telvy.data.auth.TokenResult
import tv.telvy.data.youtube.api.Rating
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

class ActionsTest {
    private fun Sent.json(): JsonObject = Json.parseToJsonElement(body!!).jsonObject

    @Test
    fun ac19RatingsSubscriptionsAndPlaylistEditsSendTheirPayloads() = envTest {
        signIn("a")
        load("actions")
        val youtube = youtube()
        val v1 = Synthetic.video(1)
        youtube.setRating(v1, Rating.Like).success()
        youtube.setRating(v1, Rating.Dislike).success()
        youtube.setRating(v1, Rating.None).success()
        youtube.subscribe(Synthetic.channel2).success()
        youtube.unsubscribe(Synthetic.channel2).success()
        youtube.addToPlaylist(Synthetic.publicPlaylist, v1).success()
        // A 2xx response without STATUS_SUCCEEDED is not a success.
        assertIs<AppError.Parsing>(youtube.removeFromPlaylist(Synthetic.publicPlaylist, v1).failure())

        assertEquals(
            listOf(
                "like/like",
                "like/dislike",
                "like/removelike",
                "subscription/subscribe",
                "subscription/unsubscribe",
                "browse/edit_playlist",
                "browse/edit_playlist",
            ),
            innerTube.map { it.endpoint },
        )
        innerTube.forEach { assertEquals("POST", it.method) }
        innerTube.take(3).forEach { assertEquals("""{"videoId":"synthVid001"}""", it.json()["target"].toString()) }
        innerTube.subList(
            3,
            5
        ).forEach { assertEquals("""["UCx1Synthetic0Channel002"]""", it.json()["channelIds"].toString()) }
        assertEquals(
            """[{"action":"ACTION_ADD_VIDEO","addedVideoId":"synthVid001"}]""",
            innerTube[5].json()["actions"].toString(),
        )
        assertEquals(
            """[{"action":"ACTION_REMOVE_VIDEO_BY_VIDEO_ID","removedVideoId":"synthVid001"}]""",
            innerTube[6].json()["actions"].toString(),
        )
        assertEquals("\"PLsyntheticPublic001\"", innerTube[5].json()["playlistId"].toString())
    }

    @Test
    fun ac19WatchLaterAddAndRemove() = envTest {
        signIn("a")
        load("watch-later")
        val youtube = youtube()
        val v1 = Synthetic.video(1)
        youtube.addToPlaylist(Synthetic.watchLater, v1).success()
        assertEquals(true, youtube.videoState(v1).success().isInWatchLater)
        youtube.removeFromPlaylist(Synthetic.watchLater, v1).success()
        assertEquals(false, youtube.videoState(v1).success().isInWatchLater)
        val edits = innerTube.filter { it.endpoint == "browse/edit_playlist" }
        assertEquals(2, edits.size)
        edits.forEach { assertEquals("\"WL\"", it.json()["playlistId"].toString()) }
        assertEquals(
            listOf("WL/ACTION_ADD_VIDEO/synthVid001", "WL/ACTION_REMOVE_VIDEO_BY_VIDEO_ID/synthVid001"),
            edits.map { it.key }
        )
    }

    @Test
    fun ac19LikedVideosChangeThroughRatings() = envTest {
        signIn("a")
        script = { if (it.isInnerTube && it.endpoint.startsWith("like/")) Reply.Json(200, "{}") else null }
        val youtube = youtube()
        youtube.removeFromPlaylist(Synthetic.liked, Synthetic.video(2)).success()
        youtube.addToPlaylist(Synthetic.liked, Synthetic.video(2)).success()
        assertEquals(listOf("like/removelike", "like/like"), innerTube.map { it.endpoint })
        innerTube.forEach { assertEquals("""{"videoId":"synthVid002"}""", it.json()["target"].toString()) }
    }

    @Test
    fun ac19ErrorObjectInA2xxMutationIsFailure() = envTest {
        signIn("a")
        script = { if (it.isInnerTube) Reply.Json(200, """{"error":{"code":400,"message":"Invalid"}}""") else null }
        assertIs<AppError.Parsing>(youtube().subscribe(Synthetic.channel1).failure())
    }

    @Test
    fun ac20MutationsAreNeverRetried() = envTest {
        signIn("a")
        val youtube = youtube()
        script = { if (it.isInnerTube) Reply.Status(503) else null }
        assertEquals(503, assertIs<AppError.Http>(youtube.setRating(Synthetic.video(1), Rating.Like).failure()).status)
        assertEquals(1, innerTube.size)
        script = { if (it.isInnerTube) Reply.Io else null }
        assertIs<AppError.Network>(youtube.addToPlaylist(Synthetic.watchLater, Synthetic.video(1)).failure())
        assertEquals(2, innerTube.size)
    }

    @Test
    fun ac20ReadsAreRetriedPerTheNetworkPolicy() = envTest {
        signIn("a")
        load("history")
        var failures = 0
        script = { if (it.isInnerTube && failures < 2) Reply.Io.also { failures++ } else null }
        youtube().history().success()
        assertEquals(3, innerTube.size)

        script = { if (it.isInnerTube) Reply.Status(503) else null }
        assertIs<AppError.Http>(youtube().subscribedChannels().failure())
        assertEquals(6, innerTube.size, "one request plus maxRetries (2)")
    }

    @Test
    fun ac21MutationsOfOneVideoAreSerialisedInCallOrder() = envTest {
        signIn("a")
        val youtube = youtube()
        val gate = CompletableDeferred<Unit>()
        script = {
            when {
                !it.isInnerTube -> null
                it.endpoint == "like/like" && it.key == "synthVid001" -> Reply.Gated(gate, Reply.Json(200, "{}"))
                else -> Reply.Json(200, "{}")
            }
        }
        val like = scope.async { youtube.setRating(Synthetic.video(1), Rating.Like) }
        val none = scope.async { youtube.setRating(Synthetic.video(1), Rating.None) }
        val other = scope.async { youtube.setRating(Synthetic.video(2), Rating.Dislike) }
        scope.runCurrent()
        // The other video's rating ran concurrently; the second rating of video 1 waits for the first.
        assertEquals(
            listOf("like/like" to "synthVid001", "like/dislike" to "synthVid002"),
            innerTube.map { it.endpoint to it.key }
        )
        assertTrue(other.isCompleted)
        gate.complete(Unit)
        like.await().success()
        none.await().success()
        assertEquals(
            listOf("like/like", "like/dislike", "like/removelike"),
            innerTube.map { it.endpoint },
        )
        assertIs<AppResult.Success<Unit>>(other.await())
    }

    /** Real threads, so this test runs outside virtual time with a minimal signed-in account. */
    @Test
    fun ac21CallOrderHoldsOnAMultiThreadedIoPool() = runBlocking {
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        val engine = MockEngine { request ->
            order += request.url.encodedPath.removePrefix("/youtubei/v1/")
            respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val account = Account("acct", "Test", null, emptyList())
        val auth = object : AuthRepository {
            override val accounts = MutableStateFlow(listOf(AuthAccount(account, AccountStatus.SignedIn)))
            override val activeAccount = MutableStateFlow<Account?>(account)
            override val loadState = MutableStateFlow(AuthLoadState.Loaded)
            override suspend fun isSecureStorageAvailable() = true
            override fun signIn(): Flow<DeviceFlowState> = emptyFlow()
            override suspend fun switchTo(accountId: String): AppResult<Unit> = AppResult.Success(Unit)
            override suspend fun switchToGuest() = Unit
            override suspend fun signOut(accountId: String): AppResult<Unit> = AppResult.Success(Unit)
        }
        val token = TokenResult.Token(Secret("ya29.synthetic-multithread"), Instant.DISTANT_FUTURE)
        val tokens = object : AccessTokenProvider {
            override suspend fun accessToken(accountId: String) = token
            override suspend fun refreshAfterRejection(accountId: String, rejected: Secret) = token
        }
        val pool = object : DispatcherProvider {
            override val main: CoroutineDispatcher get() = Dispatchers.Default
            override val io: CoroutineDispatcher get() = Dispatchers.IO
            override val default: CoroutineDispatcher get() = Dispatchers.Default
        }
        val youtube = InnerTubeFactory.create(
            engine,
            NetworkConfig(userAgent = "Telvy/test"),
            InnerTubeEnv.Config,
            auth,
            tokens,
            pool,
        )
        // Launched from one thread in call order, like a UI dispatcher.
        withContext(Dispatchers.Default.limitedParallelism(1)) {
            repeat(ROUNDS) {
                val like = async { youtube.setRating(Synthetic.video(1), Rating.Like) }
                val none = async { youtube.setRating(Synthetic.video(1), Rating.None) }
                like.await().success()
                none.await().success()
            }
        }
        assertEquals(List(ROUNDS) { listOf("like/like", "like/removelike") }.flatten(), order.toList())
    }

    private companion object {
        const val ROUNDS = 25
    }
}
