@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.youtube.innertube

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.network.createHttpClient
import tv.telvy.data.auth.TokenResult
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.Rating
import java.io.File
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@Suppress("TooManyFunctions")
class CredentialPathTest {
    /** Calls every public method once (plus a watch session), consuming exactly [loadEveryMethod]'s fixtures. */
    private suspend fun callEveryMethod(youtube: AuthenticatedYouTube): List<AppResult<*>> {
        val v1 = Synthetic.video(1)
        val recommendations = youtube.recommendations()
        val shelf = (recommendations as? AppResult.Success)?.value?.items?.firstOrNull()?.next
        return buildList {
            add(recommendations)
            add(youtube.sectionItems(shelf ?: PageToken("v1.missing")))
            add(youtube.subscriptionsFeed())
            add(youtube.history())
            add(youtube.subscribedChannels())
            add(youtube.myPlaylists())
            add(youtube.playlistEntries(Synthetic.privatePlaylist))
            add(youtube.saveTargets(v1))
            add(youtube.videoState(v1))
            add(youtube.setRating(v1, Rating.Like))
            add(youtube.setRating(v1, Rating.Dislike))
            add(youtube.setRating(v1, Rating.None))
            add(youtube.subscribe(Synthetic.channel2))
            add(youtube.unsubscribe(Synthetic.channel2))
            add(youtube.addToPlaylist(Synthetic.publicPlaylist, v1))
            add(youtube.removeFromPlaylist(Synthetic.publicPlaylist, v1))
            val session = youtube.startWatchSession(v1)
            add(session)
            (session as? AppResult.Success)?.value?.let {
                add(it.onProgress(0.seconds, isPlaying = true))
                add(it.finish(3.seconds))
            }
        }
    }

    private fun InnerTubeEnv.loadEveryMethod() {
        load("recommendations")
        load("subscriptions", 1)
        load("history", "channels", "playlists")
        load("playlist-private", 1)
        load("save-targets")
        load("video-state", 1)
        load("actions", "player")
    }

    @Test
    fun ac3EveryRequestGoesToAFixedHostWithTheActiveAccountsToken() = envTest {
        signIn("a")
        loadEveryMethod()
        callEveryMethod(youtube())
        assertEquals(19, sent.size, sent.map { it.url.encodedPath }.toString())
        assertEquals(2, stats.size)
        val token = token("a")
        assertEquals(listOf("ya29.synthetic-access-a-1"), issued.getValue("a"), "issued by the fake OAuth endpoint")
        sent.forEach { request ->
            val url = request.url.toString()
            val fixedHost = url.startsWith("https://www.youtube.com/youtubei/v1/") ||
                url.startsWith("https://s.youtube.com/api/stats/")
            assertTrue(fixedHost, request.url.encodedPath)
            assertEquals("Bearer $token", request.authorization)
            assertNull(request.headers["Cookie"])
            assertNull(request.headers["X-Goog-AuthUser"])
            assertNull(request.headers["X-Goog-Visitor-Id"])
        }
    }

    @Test
    fun ac3ProductionCodeNeverHandlesCredentials() {
        val sources = File("src/commonMain/kotlin").walkTopDown().filter { it.name.endsWith(".kt") }.toList()
        assertTrue(sources.size > 5)
        val forbidden = listOf("HttpHeaders.Authorization", "\"Authorization\"", "Bearer", "Cookie", "HttpCookies")
        sources.forEach { file ->
            val code = stripComments(file.readText())
            forbidden.forEach { assertFalse(it in code, "${file.name} contains $it") }
            if (file.name != "InnerTubeHttp.kt") assertFalse("AuthAccountKey" in code, "${file.name} sets the account")
        }
        val helper = stripComments(sources.single { it.name == "InnerTubeHttp.kt" }.readText())
        assertEquals(2, Regex("AuthAccountKey").findAll(helper).count(), "import + the one attribute put")
    }

    @Test
    fun ac4GuestCallsFailWithoutAnyRequest() = envTest {
        val youtube = youtube()
        val results = callEveryMethod(youtube)
        assertEquals(17, results.size)
        results.forEach { result ->
            assertEquals(AuthRequiredReason.NotSignedIn, assertIs<AppError.AuthRequired>(result.failure()).reason)
        }
        assertEquals(emptyList(), sent.map { it.url.toString() })
    }

    @Test
    fun ac5TokenPreflightFailuresSendNoInnerTubeRequest() = envTest {
        signIn("a")
        val youtube = youtube()
        val expected = mapOf(
            TokenResult.ReauthRequired to AuthRequiredReason.ReauthRequired,
            TokenResult.SecureStorageUnavailable to AuthRequiredReason.SecureStorageUnavailable,
            TokenResult.NotSignedIn to AuthRequiredReason.NotSignedIn,
        )
        expected.forEach { (token, reason) ->
            preflightOverride = token
            assertEquals(reason, assertIs<AppError.AuthRequired>(youtube.subscriptionsFeed().failure()).reason)
            assertEquals(
                reason,
                assertIs<AppError.AuthRequired>(youtube.setRating(Synthetic.video(1), Rating.Like).failure()).reason
            )
        }
        val network = AppError.Network("offline")
        preflightOverride = TokenResult.Failure(network)
        assertEquals(network, youtube.history().failure())
        assertEquals(emptyList(), sent.map { it.url.toString() })
    }

    @Test
    fun ac6OneRefreshAndOneRetryOn401() = envTest {
        signIn("a")
        load("subscriptions", 1)
        var calls = 0
        script = { if (it.isInnerTube && calls++ == 0) Reply.Status(401) else null }
        val page = youtube().subscriptionsFeed().success()
        assertTrue(page.items.isNotEmpty())
        val refreshes = oauthRequests.filter { "refresh_token" in it.body.orEmpty() }
        assertEquals(1, refreshes.size)
        val expected = listOf("Bearer ya29.synthetic-access-a-1", "Bearer ya29.synthetic-access-a-2")
        assertEquals(expected, innerTube.map { it.authorization })
    }

    @Test
    fun ac6SecondUnauthorizedIsReauthRequiredWithoutLoop() = envTest {
        signIn("a")
        script = { if (it.isInnerTube) Reply.Status(401) else null }
        val error = youtube().subscriptionsFeed().failure()
        assertEquals(AuthRequiredReason.ReauthRequired, assertIs<AppError.AuthRequired>(error).reason)
        assertEquals(2, innerTube.size)
        assertEquals(1, oauthRequests.count { "refresh_token" in it.body.orEmpty() })
    }

    @Test
    fun ac7ResponseAfterAnAccountSwitchIsDiscarded() = envTest {
        val a = signIn("a")
        val b = signIn("b")
        repository.switchTo(a).success()
        val youtube = youtube()
        val gate = CompletableDeferred<Unit>()
        val body = fixture("subscriptions", 0).body
        val tokenOfA = "Bearer ${token("a")}"
        script = {
            if (it.isInnerTube && it.authorization == tokenOfA) Reply.Gated(gate, Reply.Json(200, body)) else null
        }
        val asA = scope.async { youtube.subscriptionsFeed() }
        scope.runCurrent()
        assertEquals(1, innerTube.size)
        repository.switchTo(b).success()
        gate.complete(Unit)
        assertEquals(AuthRequiredReason.NotSignedIn, assertIs<AppError.AuthRequired>(asA.await().failure()).reason)

        load("subscriptions", 1)
        script = { null }
        youtube.subscriptionsFeed().success()
        assertEquals(listOf("Bearer ${token("a")}", "Bearer ${token("b")}"), innerTube.map { it.authorization })
        assertTrue(token("a") != token("b"))
    }

    @Test
    fun ac9ThirdPartyClientsNeverCarryAuthorization() = envTest {
        signIn("a")
        load("subscriptions", 1)
        youtube().subscriptionsFeed().success()
        script = { Reply.Status(204) }
        val plain = createHttpClient(engine, NetworkConfig(userAgent = "Telvy/test"))
        plain.get("https://sponsor.ajay.app/api/skipSegments/abcd")
        plain.get("https://www.youtube.com/youtubei/v1/browse")
        val thirdParty = sent.drop(1)
        assertEquals(2, thirdParty.size)
        thirdParty.forEach { assertNull(it.authorization) }
    }

    @Test
    fun ac9NoPublicApiExposesTheHttpClient() {
        listOf(InnerTubeAuthenticatedYouTube::class.java, InnerTubeFactory::class.java, InnerTubeConfig::class.java)
            .forEach { type ->
                type.methods.filter { Modifier.isPublic(it.modifiers) }.forEach { method ->
                    assertFalse(
                        HttpClient::class.java.isAssignableFrom(method.returnType),
                        "${type.simpleName}.${method.name}"
                    )
                }
                type.fields.forEach { assertFalse(HttpClient::class.java.isAssignableFrom(it.type)) }
                type.constructors.filter { Modifier.isPublic(it.modifiers) }.forEach { constructor ->
                    assertFalse(constructor.parameterTypes.any { HttpClient::class.java.isAssignableFrom(it) })
                }
            }
    }

    private fun stripComments(code: String): String =
        code.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("""//[^\n]*"""), "")
}
